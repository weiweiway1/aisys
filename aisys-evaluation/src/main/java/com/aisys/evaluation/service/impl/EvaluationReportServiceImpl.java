package com.aisys.evaluation.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.exception.BusinessException;
import com.aisys.evaluation.client.LlmClient;
import com.aisys.evaluation.dto.EvaluationReportDtos.EvaluationReportResponse;
import com.aisys.evaluation.entity.EvaluationReport;
import com.aisys.evaluation.mapper.EvaluationReportMapper;
import com.aisys.evaluation.mapper.EvaluationTaskMapper;
import com.aisys.evaluation.service.EvaluationReportService;
import com.aisys.evaluation.constant.EvaluationErrorCode;
import com.aisys.evaluation.util.EvalJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


/**
 * 评测报告服务实现。
 * <p>流程：
 * <ol>
 *   <li>从 DB 读取评测结果（overallScores / categoryScores）</li>
 *   <li>组装 prompt = SYSTEM_TEMPLATE + 动态数据上下文</li>
 *   <li>调用 OpenAI 兼容 API（支持本地部署模型，Key 可选）</li>
 *   <li>存储 Markdown + HTML 到 evaluation_report 表</li>
 * </ol>
 */
@Service
public class EvaluationReportServiceImpl implements EvaluationReportService {

    private static final Logger log = LoggerFactory.getLogger(EvaluationReportServiceImpl.class);

    private final EvaluationReportMapper reportMapper;
    private final EvaluationTaskMapper taskMapper;
    private final org.springframework.transaction.support.TransactionTemplate transactionTemplate;
    private final LlmClient llmClient;
    private final com.aisys.evaluation.report.ReportEvidenceService evidenceService;
    private final com.aisys.evaluation.report.ReportPromptEngine promptEngine;

    public EvaluationReportServiceImpl(EvaluationReportMapper reportMapper, EvaluationTaskMapper taskMapper,
            org.springframework.transaction.PlatformTransactionManager transactionManager, LlmClient llmClient,
            com.aisys.evaluation.report.ReportEvidenceService evidenceService,
            com.aisys.evaluation.report.ReportPromptEngine promptEngine) {
        this.reportMapper=reportMapper;
        this.taskMapper=taskMapper;
        this.transactionTemplate=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        this.llmClient=llmClient;
        this.evidenceService=evidenceService;
        this.promptEngine=promptEngine;
    }

    // ==================== 查询接口 ====================

    @Override
    @Transactional(readOnly = true)
    public EvaluationReportResponse getReportByTaskId(Long taskId) {
        Long tenantId = currentTenant();
        EvaluationReport report = reportMapper.selectByTaskId(taskId, tenantId);
        if (report == null) {
            // 返回空记录（前端可据此显示"报告生成中"或"暂无报告"）
            return new EvaluationReportResponse(
                    null, taskId, "pending", null, null, null, null, null, null, null);
        }
        return toResponse(report);
    }

    @Override
    @Transactional(readOnly = true)
    public String getReportMd(Long taskId) {
        Long tenantId = currentTenant();
        EvaluationReport report = reportMapper.selectByTaskId(taskId, tenantId);
        return report != null ? report.getContentMd() : null;
    }

    @Override
    @Transactional(readOnly = true)
    public String getReportHtml(Long taskId) {
        Long tenantId = currentTenant();
        EvaluationReport report = reportMapper.selectByTaskId(taskId, tenantId);
        return report != null ? report.getContentHtml() : null;
    }

    @Override
    @Transactional
    public void deleteReport(Long taskId) {
        Long tenantId = currentTenant();
        reportMapper.deleteByTaskId(taskId, tenantId);
    }

    // ==================== 异步生成 ====================

    /**
     * 异步生成报告（由 @Async 在独立线程执行，不阻塞请求方）。
     * 幂等：同一 taskId 已有 completed 报告且 !force 时跳过。
     */
    @Override
    @Async("evaluationReportExecutor")
    public void generateReportAsync(Long taskId, boolean force) {
        // 同步调用场景：UserContext 可用
        Long tenantId = UserContext.getTenantId();
        if (tenantId == null) {
            log.error("[ReportGen] 同步调用但缺少租户上下文，放弃生成报告 taskId={}", taskId);
            return;
        }
        doGenerateReport(taskId, force, tenantId);
    }

    @Override
    @Async("evaluationReportExecutor")
    public void generateReportAsync(Long taskId, boolean force, Long tenantId) {
        log.info("[ReportGen] 异步入口 taskId={} force={} tenantId={}", taskId, force, tenantId);
        // 异步线程场景：使用传入的 tenantId
        if (tenantId == null) {
            log.warn("[ReportGen] tenantId 为 null，尝试从 UserContext 获取");
            // 降级：走两参数版本（尝试 UserContext）
            generateReportAsync(taskId, force);
            return;
        }
        // 设置 UserContext（ThreadLocal），让 RLS 拦截器（TenantContextInterceptor）能拿到租户 ID
        // RLS 拦截器会在每条 SQL 前执行 SET LOCAL app.tenant_id = <tenantId>
        try {
            UserContext.set(new UserContext.CurrentUser(null, tenantId, java.util.List.of(), "report-gen", null, false));
            log.info("[ReportGen] UserContext 已设置 tenantId={}，开始执行报告生成", tenantId);
            doGenerateReport(taskId, force, tenantId);
        } catch (Exception e) {
            log.error("[ReportGen] 报告生成异常 taskId={} tenantId={} : {}", taskId, tenantId, e.getMessage(), e);
            throw e;  // 让 @Async 的异常处理机制处理
        } finally {
            UserContext.clear();
            log.debug("[ReportGen] UserContext 已清理");
        }
    }

    /** 状态分别提交，LLM 不占用数据库事务；任务行锁串行化报告认领。 */
    private void doGenerateReport(Long taskId, boolean force, Long tenantId) {
        EvaluationReport report=transactionTemplate.execute(status -> {
            if(taskMapper.selectByIdAndTenantForUpdate(taskId,tenantId)==null)
                throw new BusinessException(EvaluationErrorCode.EVALUATION_TASK_NOT_FOUND);
            EvaluationReport existing=reportMapper.selectByTaskId(taskId,tenantId);
            if(existing!=null && ("generating".equals(existing.getStatus()) ||
                    "completed".equals(existing.getStatus()) && !force)) {
                log.info("[ReportGen] 跳过重复生成 taskId={} status={}",taskId,existing.getStatus());
                return null;
            }
            if(existing!=null)reportMapper.deleteByTaskId(taskId,tenantId);
            EvaluationReport created=new EvaluationReport();
            created.setTenantId(tenantId); created.setEvaluationTaskId(taskId); created.setStatus("generating");
            reportMapper.insert(created);
            return created;
        });
        if(report==null)return;
        String context=null;
        try {
            var snapshot=evidenceService.load(taskId,tenantId);
            var evidence=evidenceService.assemble(snapshot);
            context=promptEngine.userPrompt(evidence);
            String inputContext=context;
            transactionTemplate.executeWithoutResult(status -> reportMapper.updateStatusAndContent(
                    report.getId(),tenantId,"generating",null,null,null,inputContext,null));
            LlmClient.Completion completion=llmClient.generate(promptEngine.systemPrompt(),context);
            JsonNode analysis;
            boolean draftFallback=false;
            try { analysis=promptEngine.validate(completion.content(),evidence); }
            catch(IllegalArgumentException invalid) {
                // 只重试一次；保留原始事实，不把无效回答当成新的证据。
                log.warn("[ReportGen] 输出校验失败，修正重试 taskId={} reason={}",taskId,invalid.getMessage());
                completion=llmClient.generate(promptEngine.systemPrompt()+
                        "\n上次输出未通过结构或来源引用校验："+invalid.getMessage()+"。请严格按 JSON 契约重新生成。",context);
                try { analysis=promptEngine.validate(completion.content(),evidence); }
                catch(IllegalArgumentException rejected) {
                    // 模型已有响应但两次内容不合规时，使用同一证据的系统草稿；草稿也必须通过全部校验。
                    analysis=promptEngine.validate(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(evidence.get("analysisDraft")),evidence);
                    draftFallback=true;
                    log.warn("[ReportGen] 使用已校验系统草稿 taskId={} reason={}",taskId,rejected.getMessage());
                }
            }
            var audited=new java.util.LinkedHashMap<String,Object>(evidence);
            audited.put("generationAudit",java.util.Map.of("analysisMode",draftFallback?"verified_draft_fallback":"validated_llm",
                    "llmModel",completion.model(),"promptVersion",promptEngine.VERSION));
            String savedContext=promptEngine.userPrompt(audited);
            String md=promptEngine.render(evidence,analysis);
            String html=markdownToHtml(md);
            String model=completion.model();
            transactionTemplate.executeWithoutResult(status -> reportMapper.updateStatusAndContent(
                    report.getId(),tenantId,"completed",md,html,model,savedContext,null));
            log.info("[ReportGen] 报告生成完成 taskId={} id={} promptVersion={}",taskId,report.getId(),promptEngine.VERSION);
        } catch(Exception e) {
            log.error("[ReportGen] 报告生成失败 taskId={} type={}",taskId,e.getClass().getSimpleName());
            String savedContext=context;
            String message=e instanceof IllegalArgumentException ? "报告输出校验失败："+e.getMessage()
                    : e instanceof IllegalStateException ? e.getMessage() : "报告生成失败，请检查评测数据和模型服务";
            transactionTemplate.executeWithoutResult(status -> reportMapper.updateStatusAndContent(
                    report.getId(),tenantId,"failed",null,null,null,savedContext,truncate(message,1000)));
        }
    }

    // ==================== Markdown → HTML ====================

    /** 生成器只输出标题、段落、表格和列表；逐行转换且所有内容经过 HTML 转义。 */
    static String markdownToHtml(String md) {
        if (md == null || md.isBlank()) return "";
        StringBuilder html=new StringBuilder("<html><head><meta charset='utf-8'></head><body>");
        boolean table=false, list=false;
        for(String line:md.split("\\R")) {
            String text=line.strip();
            if(text.startsWith("|") && text.endsWith("|")) {
                if(list){html.append("</ul>");list=false;}
                if(text.matches("\\|[ :|\\-]+\\|"))continue;
                boolean header=!table;
                if(!table){html.append("<table border='1'>");table=true;}
                html.append("<tr>");
                for(String cell:text.substring(1,text.length()-1).split("(?<!\\\\)\\|")) {
                    String tag=header?"th":"td";
                    html.append("<").append(tag).append(">").append(htmlText(cell.strip())).append("</").append(tag).append(">");
                }
                html.append("</tr>");continue;
            }
            if(table){html.append("</table>");table=false;}
            if(text.startsWith("- ")) {
                if(!list){html.append("<ul>");list=true;}
                html.append("<li>").append(htmlText(text.substring(2))).append("</li>");continue;
            }
            if(list){html.append("</ul>");list=false;}
            if(text.isEmpty())continue;
            var heading=java.util.regex.Pattern.compile("^(#{1,6}) (.+)$").matcher(text);
            if(heading.matches()) {
                int level=heading.group(1).length();
                html.append("<h").append(level).append(">").append(htmlText(heading.group(2))).append("</h").append(level).append(">");
            }else html.append("<p>").append(htmlText(text)).append("</p>");
        }
        if(table)html.append("</table>");if(list)html.append("</ul>");
        return html.append("</body></html>").toString();
    }
    private static String htmlText(String text) {
        String plain=text.replace("\\|","|").replace("\\[","[").replace("\\]","]").replace("\\*","*").replace("\\`","`")
                .replace("&lt;","<").replace("&gt;",">").replace("&amp;","&");
        return plain.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");
    }

    // ==================== helpers ====================

    private EvaluationReportResponse toResponse(EvaluationReport r) {
        return new EvaluationReportResponse(
                r.getId(), r.getEvaluationTaskId(), r.getStatus(),
                r.getContentMd(), r.getContentHtml(),
                r.getLlmModel(), r.getPromptSummary(),
                r.getErrorMessage(), r.getGeneratedAt(), r.getCreatedAt());
    }

    private Long currentTenant() {
        Long t = UserContext.getTenantId();
        if (t == null) throw new BusinessException(EvaluationErrorCode.EVALUATION_INTERNAL_ERROR);
        return t;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
