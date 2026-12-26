package com.aisys.evaluation.report;

import com.aisys.common.core.exception.BusinessException;
import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.response.ApiResponse;
import com.aisys.evaluation.client.DatasetClient;
import com.aisys.evaluation.client.ModelClient;
import com.aisys.evaluation.constant.EvaluationErrorCode;
import com.aisys.evaluation.entity.*;
import com.aisys.evaluation.mapper.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Supplier;

/** 先读取租户内数据库快照，再在事务外补充版本元数据。事实和缺口都显式传给 LLM。 */
@Service
public class ReportEvidenceService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final EvaluationTaskMapper tasks;
    private final EvaluationResultMapper results;
    private final EvaluationSubtaskMapper subtasks;
    private final BenchmarkMapper benchmarks;
    private final ReportProjectMapper projects;
    private final ModelClient models;
    private final DatasetClient datasets;

    public ReportEvidenceService(EvaluationTaskMapper tasks, EvaluationResultMapper results,
            EvaluationSubtaskMapper subtasks, BenchmarkMapper benchmarks, ReportProjectMapper projects,
            ModelClient models, DatasetClient datasets) {
        this.tasks=tasks; this.results=results; this.subtasks=subtasks; this.benchmarks=benchmarks;
        this.projects=projects; this.models=models; this.datasets=datasets;
    }

    public record Snapshot(EvaluationTask task, Benchmark benchmark, Map<String,Object> project,
                           List<EvaluationResult> results, List<EvaluationSubtask> subtasks) {}

    @Transactional(readOnly=true)
    public Snapshot load(Long taskId, Long tenantId) {
        var task = tasks.selectByIdAndTenant(taskId, tenantId);
        if (task == null) throw new BusinessException(EvaluationErrorCode.EVALUATION_TASK_NOT_FOUND);
        String saved = projects.snapshot(taskId, tenantId);
        Benchmark benchmark = saved != null ? com.aisys.evaluation.service.RunHistory.restore(saved)
                : task.getBenchmarkId()==null ? null : benchmarks.selectByIdAndTenant(task.getBenchmarkId(),tenantId);
        return new Snapshot(task, benchmark,
                task.getProjectId()==null ? null : projects.selectForReport(task.getProjectId(),tenantId),
                results.selectByTaskId(taskId,tenantId), subtasks.selectByParentTaskId(taskId,tenantId));
    }

    public Map<String,Object> assemble(Snapshot s) {
        var previous=UserContext.get();
        try {
            // 异步入口只有租户。下游 HeaderAuthFilter 还需要真实用户 ID 才会建立租户上下文。
            // 使用已按租户查出的任务创建者，不赋予管理员角色或跨租户权限。
            if(previous!=null && previous.userId()==null && s.task().getCreatedBy()!=null)
                UserContext.set(new UserContext.CurrentUser(s.task().getCreatedBy(),previous.tenantId(),List.of(),
                        "report-gen",previous.traceId(),false));
            return assembleScoped(s);
        } finally {
            if(previous==null)UserContext.clear();else UserContext.set(previous);
        }
    }

    private Map<String,Object> assembleScoped(Snapshot s) {
        var t=s.task(); var b=s.benchmark();
        List<String> gaps = new ArrayList<>();
        Map<String,Object> evidence = map("promptVersion", ReportPromptEngine.VERSION,
                "task", map("source", "T"+t.getId(), "id", t.getId(), "name", t.getName(),
                        "status",t.getStatus(),"projectId",t.getProjectId(),"benchmarkId",t.getBenchmarkId(),
                        "startedAt",str(t.getStartedAt()),"completedAt",str(t.getCompletedAt()),
                        "config",parse(t.getConfig(),gaps,"任务配置")),
                "project", s.project()==null ? null : map("source","P"+t.getProjectId(),"metadata",s.project()));
        if (s.project()==null) gaps.add(t.getProjectId()==null ? "任务未关联项目，项目业务目标和验收要求未提供。" : "关联项目元数据不可用。");
        if (b==null) gaps.add("测评集元数据不可用。");
        Object definitions = b==null ? null : parse(b.getMetricsConfig(),gaps,"指标定义");
        evidence.put("benchmark",b==null ? null : map("source","B"+b.getId(),"id",b.getId(),"name",b.getName(),
                "category",b.getCategory(),"description",b.getDescription(),"metricDefinitions",definitions,
                "evaluationConfig",parse(b.getEvalConfig(),gaps,"评测配置"),"supplementaryRequirements",b.getPromptTemplate()));
        if (definitions==null || definitions instanceof Map<?,?> m && m.isEmpty()) gaps.add("未配置结构化指标定义/验收阈值，不能认定达标或可部署。");

        List<Map<String,Object>> datasetList=new ArrayList<>();
        if (b!=null) for (Long id:ids(b.getDatasetVersionIds(),gaps,"数据集版本")) {
            var meta=fetch(()->datasets.getVersionById(id));
            if (meta==null) gaps.add("数据集版本 D"+id+" 元数据不可用。");
            datasetList.add(map("source","D"+id,"versionId",id,"metadataStatus",meta==null?"unavailable":"available",
                    "metadata",pick(meta,"datasetId","datasetName","version","datasetDescription","taskType","format",
                            "sampleCount","rowCount","columnInfo","checksum","status")));
        }
        evidence.put("datasets",datasetList);
        if (datasetList.isEmpty()) gaps.add("未关联可识别的数据集版本。");
        gaps.add("数据集登记样本量和 rowCount 不等于本次实际评测样本数；各模型样本数不得相加为独立样本量。");

        Set<Long> modelIds=new LinkedHashSet<>(ids(t.getModelVersionIds(),gaps,"模型版本"));
        s.results().forEach(r->modelIds.add(r.getModelVersionId()));
        s.subtasks().forEach(st->modelIds.add(st.getModelVersionId()));
        List<Map<String,Object>> modelList=new ArrayList<>();
        for(Long id:modelIds) {
            var meta=fetch(()->models.getVersionById(id));
            if(meta==null) gaps.add("模型版本 M"+id+" 元数据不可用，保留版本 ID 及评测事实。");
            modelList.add(map("source","M"+id,"versionId",id,"metadataStatus",meta==null?"unavailable":"available",
                    "metadata",pick(meta,"modelId","modelName","version","modelDescription","taskType","framework","status","config","checksum")));
        }
        evidence.put("models",modelList);
        List<Map<String,Object>> resultList=new ArrayList<>();
        for(var r:s.results()) {
            if(r.getSampleCount()==null || r.getSampleCount()<=0) gaps.add("R"+r.getId()+" 未记录有效实际样本数，不能用数据集总量替代或计算错误样本数。");
            Object overall=parse(r.getOverallScores(),gaps,"R"+r.getId()+" 总体指标");
            Object groups=parse(r.getCategoryScores(),gaps,"R"+r.getId()+" 分组指标");
            if(groups==null || groups instanceof Map<?,?> m && m.isEmpty()) gaps.add("R"+r.getId()+" 无类别/分组指标，无法定位特定类别的弱项。");
            resultList.add(map("source","R"+r.getId(),"id",r.getId(),"modelVersionId",r.getModelVersionId(),
                    "benchmarkId",r.getBenchmarkId(),"evaluatedSampleCount",r.getSampleCount(),
                    "overallScores",overall,"categoryScores",groups,"completedAt",str(r.getCompletedAt()),
                    "detailFileRecorded",r.getDetailPath()!=null && !r.getDetailPath().isBlank()));
        }
        if(resultList.isEmpty()) gaps.add("没有持久化评测结果，不能生成性能结论。");
        for(var result:resultList) for(var model:modelList)
            if(Objects.equals(result.get("modelVersionId"),model.get("versionId")) && model.get("metadata") instanceof Map<?,?> metadata)
                {
                    result.put("taskType",metadata.get("taskType"));
                    if(metadata.get("modelName")!=null)result.put("modelLabel",metadata.get("modelName")+(metadata.get("version")==null?"":" "+metadata.get("version")));
                }
        for(var result:resultList) {
            Object modelDefinitions=null;
            for(var model:modelList)if(Objects.equals(result.get("modelVersionId"),model.get("versionId")) && model.get("metadata") instanceof Map<?,?> meta && meta.get("config") instanceof Map<?,?> cfg)
                modelDefinitions=cfg.get("metricDefinitions");
            Map<String,Object> resolved=new LinkedHashMap<>();
            if(result.get("overallScores") instanceof Map<?,?> scores)for(Object key:scores.keySet()) {
                var def=ReportMetricExplainer.definition(definitions,String.valueOf(key));
                if(def.isEmpty())def=ReportMetricExplainer.definition(modelDefinitions,String.valueOf(key));
                if(!def.isEmpty())resolved.put(String.valueOf(key),def);
            }
            result.put("metricDefinitions",resolved);
            var facts=ReportMetricExplainer.describe(result,resolved);
            result.put("metricFacts",facts);
            result.put("supportedRelationships",ReportMetricExplainer.relationships(facts));
        }
        evidence.put("results",resultList);
        Map<String,Object> checklist=new LinkedHashMap<>();
        for(var r:resultList) {
            List<String> keys=new ArrayList<>();
            if(r.get("overallScores") instanceof Map<?,?> scores)
                scores.forEach((k,v)->{if(v instanceof Number)keys.add(String.valueOf(k));});
            checklist.put(String.valueOf(r.get("source")),keys);
        }
        evidence.put("analysisChecklist",checklist);
        var analysis=ReportAnalysisPlanner.build(resultList,datasetList,definitions);
        if(resultList.isEmpty()) {
            var entry=map("title","执行情况","metrics",List.of(),"evidence",List.of("T"+t.getId()),"text","本任务的执行情况应结合实际子任务状态解读。");
            analysis=map("summary",map("text","本次报告用于说明任务执行情况。","evidence",List.of("T"+t.getId())),"findings",List.of(entry),"risks",List.of(),
                    "recommendations",List.of(map("priority","P1","action","核对任务执行状态","reason","确认评测执行结果是后续分析的基础。","verification","检查子任务状态及错误记录后重试。","evidence",List.of("T"+t.getId()))),
                    "conclusion",map("text","先完成评测执行，再分析模型表现。","evidence",List.of("T"+t.getId())));
        }
        evidence.put("requiredFindings",analysis.get("findings"));
        evidence.put("analysisDraft",analysis);
        List<Map<String,Object>> subtaskList=new ArrayList<>();
        for(var st:s.subtasks()) subtaskList.add(map("source","S"+st.getId(),"id",st.getId(),"modelVersionId",st.getModelVersionId(),
                "status",st.getStatus(),"error",st.getErrorMessage(),"startedAt",str(st.getStartedAt()),"completedAt",str(st.getCompletedAt())));
        evidence.put("subtasks",subtaskList);
        evidence.put("dataSources",List.of("evaluation_task","project (tenant scoped)","benchmark","evaluation_result","evaluation_subtask",
                "model version API (current metadata)","dataset version API (current metadata)"));
        evidence.put("limitations",gaps);
        evidence.put("decisionPolicy","本报告提供评测分析，不自动批准部署；未提供验收阈值/实际样本量/独立评测划分时结论为证据不足。");
        // 严格限制上下文大小；不静默截断模型、样本量、指标等事实。
        @SuppressWarnings("unchecked") var cleaned=(Map<String,Object>)sanitize(evidence,0);
        try { if(JSON.writeValueAsString(cleaned).length()>48000) throw new IllegalArgumentException("报告上下文超过 48000 字符，请缩小评测范围后生成报告"); }
        catch(com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalArgumentException("报告上下文无法序列化",ex); }
        return cleaned;
    }

    static Map<String,Object> map(Object... pairs) {
        Map<String,Object> out=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) out.put((String)pairs[i],pairs[i+1]);
        return out;
    }
    private static String str(Object v) { return v==null?null:v.toString(); }
    private static Map<String,Object> fetch(Supplier<ApiResponse<Map<String,Object>>> call) {
        try { var r=call.get(); return r!=null && r.isSuccess()?r.data():null; }
        catch(Exception e) { return null; } // 原始异常可能包含内网地址/认证信息，不放入提示词。
    }
    private static Object pick(Map<String,Object> in,String... keys) {
        if(in==null)return null;
        Map<String,Object> out=new LinkedHashMap<>();
        for(String k:keys)out.put(k,in.get(k));
        return out;
    }
    private static Object parse(String json,List<String> gaps,String label) {
        if(json==null || json.isBlank())return null;
        try{return JSON.readValue(json,Object.class);}catch(Exception e){gaps.add(label+" 无法解析，已排除。");return null;}
    }
    private static List<Long> ids(String json,List<String> gaps,String label) {
        Object value=parse(json,gaps,label);
        if(value instanceof List<?> values) {
            List<Long> out=new ArrayList<>();
            for(Object v:values) if(v instanceof Number n)out.add(n.longValue());
            return out;
        }
        return List.of();
    }
    /** 配置中的凭据/地址不进入 LLM；描述作为不可信文本，绝不拼入 system role。 */
    static Object sanitize(Object value,int depth) {
        if(depth>12) return "[嵌套过深，省略]";
        if(value instanceof Map<?,?> m) {
            Map<String,Object> out=new LinkedHashMap<>();
            m.forEach((k,v)-> {
                String key=String.valueOf(k);
                if(key.toLowerCase(Locale.ROOT).matches(".*(password|secret|token|credential|authorization|api.?key|access.?key|private.?key|cookie|dsn|connectionstring|url|endpoint|storagepath).*")) return;
                out.put(key,sanitize(v,depth+1));
            }); return out;
        }
        if(value instanceof List<?> values) return values.stream().map(v->sanitize(v,depth+1)).toList();
        if(value instanceof String text) return text.replaceAll("https?://[^\\s\\\"<>]+","[地址已隐藏]");
        return value;
    }
}
