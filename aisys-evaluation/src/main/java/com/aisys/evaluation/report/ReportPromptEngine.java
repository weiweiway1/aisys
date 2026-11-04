package com.aisys.evaluation.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** 可版本化的提示词、结构/引用校验，以及不经 LLM 改写的事实表。 */
@Component
public class ReportPromptEngine {
    public static final String VERSION="evaluation-report-v4";
    private static final ObjectMapper JSON=new ObjectMapper();
    private final String system;
    public ReportPromptEngine() {
        try(var in=new ClassPathResource("prompts/"+VERSION+".txt").getInputStream()) {
            system=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        } catch(Exception e){throw new IllegalStateException("无法加载报告提示词",e);}
    }
    public String systemPrompt(){return system;}
    public String userPrompt(Map<String,Object> evidence) {
        try{var view=JSON.valueToTree(evidence);
            ((com.fasterxml.jackson.databind.node.ObjectNode)view).remove(java.util.List.of("limitations","dataSources","decisionPolicy"));
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(presentValues(view));}
        catch(Exception e){throw new IllegalArgumentException("无法序列化报告证据",e);}
    }
    /** 用户可见生成上下文仅包含成功关联的业务信息；诊断仍留在服务的证据对象中。 */
    private static JsonNode presentValues(JsonNode node) {
        if(node.isObject()) {
            var out=JSON.createObjectNode();
            node.properties().forEach(e->{
                JsonNode v=presentValues(e.getValue());
                if(!v.isNull() && !(v.isTextual() && v.asText().isBlank()) && !(v.isContainerNode() && v.isEmpty()))out.set(e.getKey(),v);
            });return out;
        }
        if(node.isArray()) {var out=JSON.createArrayNode();node.forEach(v->{if(!v.has("metadataStatus") || !v.path("metadataStatus").asText().equals("unavailable"))out.add(presentValues(v));});return out;}
        return node;
    }
    public JsonNode validate(String answer, Map<String,Object> evidence) {
        if(answer==null || answer.length()>30000)throw new IllegalArgumentException("分析正文为空或过长");
        JsonNode root;
        try {
            // 部分模型仍会添加围栏；只接受包裹整个 JSON 的单一围栏。
            String raw=answer.strip().replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
            root=JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(raw);
        }catch(Exception e){throw new IllegalArgumentException("输出不是完整 JSON");}
        if(root==null || !root.isObject())throw new IllegalArgumentException("输出必须为 JSON 对象");
        JsonNode data=JSON.valueToTree(evidence);
        Set<String> refs=new HashSet<>();
        for(String field:List.of("task","project","benchmark")) if(data.path(field).hasNonNull("source"))refs.add(data.path(field).path("source").asText());
        for(String field:List.of("models","datasets","results","subtasks"))data.path(field).forEach(n->refs.add(n.path("source").asText()));
        check(root.path("summary"),refs,"text"); check(root.path("conclusion"),refs,"text");
        for(String section:List.of("findings","risks","recommendations")) {
            JsonNode rows=root.path(section);
            if(!rows.isArray() || (!section.equals("risks") && rows.isEmpty()) || rows.size()>(section.equals("findings")?32:6))throw new IllegalArgumentException(section+" 条目数量不符合要求");
            for(JsonNode row:rows) {
                if(section.equals("recommendations")) {
                    check(row,refs,"action","reason","verification");
                    if(!Set.of("P1","P2","P3").contains(row.path("priority").asText()))throw new IllegalArgumentException("建议优先级非法");
                } else check(row,refs,"title","text");
            }
        }
        Map<String,Set<String>> expected=new LinkedHashMap<>(),covered=new LinkedHashMap<>();
        for(JsonNode result:data.path("results")) {
            Set<String> keys=new HashSet<>();
            result.path("overallScores").properties().forEach(e->{if(e.getValue().isNumber())keys.add(e.getKey());});
            expected.put(result.path("source").asText(),keys);
            covered.put(result.path("source").asText(),new HashSet<>());
        }
        for(JsonNode finding:root.path("findings")) {
            if(!finding.path("metrics").isArray())throw new IllegalArgumentException("findings 缺少 metrics 数组");
            for(JsonNode key:finding.path("metrics")) {
                boolean exists=false;
                for(JsonNode ref:finding.path("evidence")) {
                    if(expected.getOrDefault(ref.asText(),Set.of()).contains(key.asText())) {
                        covered.get(ref.asText()).add(key.asText()); exists=true;
                    }
                }
                if(!exists)throw new IllegalArgumentException("分析指标与引用结果不匹配");
            }
        }
        for(String ref:expected.keySet()) if(!covered.get(ref).containsAll(expected.get(ref)))
            throw new IllegalArgumentException("结果 "+ref+" 未覆盖指标 "+expected.get(ref).stream().filter(k->!covered.get(ref).contains(k)).toList()+"，请在 findings.metrics 中补齐并解读");
        // 百分比只能来自实际结果中的 [0,1] 数值，允许正常显示精度的舍入。
        Set<String> percentages=new HashSet<>();
        for(JsonNode result:data.path("results")) {
            collectPercentages(result.path("overallScores"),percentages);
            collectPercentages(result.path("categoryScores"),percentages);
        }
        collectPercentages(data.path("benchmark").path("metricDefinitions"),percentages);
        collectTextPercentages(data,percentages);
        var matcher=java.util.regex.Pattern.compile("(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*[%％]").matcher(root.toString());
        while(matcher.find()) if(!percentages.contains(new BigDecimal(matcher.group(1)).stripTrailingZeros().toPlainString()))
            throw new IllegalArgumentException("分析包含无依据百分比 "+matcher.group(1)+"%，请只用证据原值或正常舍入值");
        // 小模型偶尔将数据增强直接等同于泛化保证；对这类无依据评价回退到同一证据的已核对草稿。
        restoreGroundedText(root,data.path("analysisDraft"));
        checkUnsupportedInterpretations(root,data);
        return root;
    }
    private static void restoreGroundedText(JsonNode answer,JsonNode draft) {
        if(!draft.isObject())return;
        for(String key:List.of("summary","conclusion"))restoreClaim(answer.path(key),draft.path(key));
        for(JsonNode finding:answer.path("findings"))for(JsonNode candidate:draft.path("findings"))
            if(finding.path("metrics").equals(candidate.path("metrics")) && finding.path("evidence").equals(candidate.path("evidence")))restoreClaim(finding,candidate);
    }
    private static void restoreClaim(JsonNode node,JsonNode draft) {
        String text=node.path("text").asText();
        if(draft.path("text").isTextual() && text.matches("(?s).*(确保.{0,30}(泛化|鲁棒|准确|稳定)|较为理想|准确性较高|效率较高|表现良好|表现优秀|推理速度快|推理速度较快|后处理时间较长).*")) {
            ((com.fasterxml.jackson.databind.node.ObjectNode)node).put("text",draft.path("text").asText());
        }
    }
    /** 针对实测出现的无依据根因、单位和定性评级增加保守校验；不替代人工语义审阅。 */
    private static void checkUnsupportedInterpretations(JsonNode answer,JsonNode data) {
        List<String> texts=new ArrayList<>();collectAnalysisText(answer,texts);
        String definitions=data.path("benchmark").path("metricDefinitions").toString();
        boolean hasDefinitions=data.path("results").findValues("metricDefinitions").stream().anyMatch(n->n.isContainerNode() && !n.isEmpty()) || !definitions.equals("null") && !definitions.equals("{}") && !definitions.isBlank() && !definitions.equals("\"\"");
        boolean hasTrainMetrics=data.path("results").toString().matches("(?s).*\"(?:train[_/]|training[_/])[^\"]*\".*");
        for(String text:texts) {
            for(String sentence:text.split("[。！？；]")) {
                if(!hasTrainMetrics && sentence.contains("过拟合") &&
                        !sentence.matches("(?s).*(不能|无法|不足以|不意味着|不可|不构成|尚不能|不等于).{0,25}过拟合.*"))
                    throw new IllegalArgumentException("无训练/验证对照，不能把 Top-5 或总体分数归因为过拟合；请删除该归因");
                if(!hasDefinitions && sentence.matches("(?s).*\\d+(?:\\.\\d+)?\\s*(毫秒|微秒|秒|ms\\b|fps\\b).*"))
                    throw new IllegalArgumentException("指标未定义单位，不得给运行指标添加秒/毫秒/FPS");
                if(!hasDefinitions && sentence.matches("(?s).*(表现良好|表现优秀|准确率较高|较高的准确|推理速度快|速度非常快|响应时间较快|速度较慢|相对耗时).*"))
                    throw new IllegalArgumentException("缺少单位/基线/阈值，不得判断表现良好、准确率较高或运行快慢；请描述事实与判断边界");
            }
        }
    }
    private static void collectAnalysisText(JsonNode node,List<String> texts) {
        if(node.isObject()) node.properties().forEach(e->{
            if(!Set.of("evidence","metrics","priority").contains(e.getKey()))collectAnalysisText(e.getValue(),texts);
        });
        else if(node.isArray())node.forEach(n->collectAnalysisText(n,texts));
        else if(node.isTextual())texts.add(node.asText());
    }
    private static void collectPercentages(JsonNode node,Set<String> allowed) {
        if(node.isNumber() && node.asDouble()>=0 && node.asDouble()<=1) {
            for(BigDecimal ratio:List.of(node.decimalValue(),BigDecimal.ONE.subtract(node.decimalValue())))
                for(int scale=0;scale<=6;scale++)allowed.add(ratio.multiply(BigDecimal.valueOf(100))
                        .setScale(scale,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
        } else if(node.isContainerNode()) node.forEach(n->collectPercentages(n,allowed));
    }
    private static void collectTextPercentages(JsonNode node,Set<String> allowed) {
        if(node.isTextual()) {
            var matcher=java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[%％]").matcher(node.asText());
            while(matcher.find())allowed.add(new BigDecimal(matcher.group(1)).stripTrailingZeros().toPlainString());
        }else if(node.isContainerNode())node.forEach(n->collectTextPercentages(n,allowed));
    }
    private void check(JsonNode node,Set<String> refs,String... fields) {
        for(String f:fields) if(!node.path(f).isTextual() || node.path(f).asText().isBlank() || node.path(f).asText().length()>2400)
            throw new IllegalArgumentException("分析字段 "+f+" 缺失或超长");
        JsonNode cited=node.path("evidence");
        if(!cited.isArray() || cited.isEmpty())throw new IllegalArgumentException("分析缺少来源引用");
        for(JsonNode ref:cited)if(!ref.isTextual() || !refs.contains(ref.asText()))throw new IllegalArgumentException("分析引用了不存在的来源");
    }
    public String render(Map<String,Object> evidence,JsonNode analysis) {
        JsonNode d=JSON.valueToTree(evidence), task=d.path("task");
        StringBuilder out=new StringBuilder("# ").append(cell(task.path("name"))).append(" — 模型评测报告\n\n");
        out.append("## 一、先看整体判断\n\n").append(paragraph(analysis.path("summary"))).append("\n\n");
        out.append("## 二、评测对象与数据范围\n\n| 评测信息 | 内容 |\n| --- | --- |\n");
        row(out,"评测任务",task.path("name"));row(out,"测评集",d.path("benchmark").path("name"));
        row(out,"评测完成时间（UTC）",task.path("completedAt"));
        if(has(d.path("project").path("metadata").path("name")))row(out,"所属项目",d.path("project").path("metadata").path("name"));
        for(JsonNode m:d.path("models")) {
            var meta=m.path("metadata");if(!has(meta.path("modelName")))continue;
            out.append("\n### ").append(cell(meta.path("modelName")));
            if(has(meta.path("version")))out.append(" · ").append(cell(meta.path("version")));
            out.append("\n\n");
            if(has(meta.path("framework")))out.append("技术框架：").append(cell(meta.path("framework"))).append("。\n\n");
            if(has(meta.path("modelDescription")))out.append(cell(meta.path("modelDescription"))).append("\n\n");
        }
        for(JsonNode ds:d.path("datasets")) {
            var meta=ds.path("metadata");if(!has(meta.path("datasetName")))continue;
            out.append("### ").append(cell(meta.path("datasetName")));
            if(has(meta.path("version")))out.append(" · ").append(cell(meta.path("version")));
            out.append("\n\n");
            if(has(meta.path("datasetDescription")))out.append(cell(meta.path("datasetDescription"))).append("\n\n");
            else if(has(meta.path("sampleCount")))out.append("登记样本规模：").append(cell(meta.path("sampleCount"))).append("。\n\n");
        }
        out.append("## 三、指标结果与读数说明\n\n");
        boolean counts=false;
        for(JsonNode r:d.path("results"))if(r.path("evaluatedSampleCount").asInt(0)>0)counts=true;
        out.append(counts?"| 模型 | 评测样本数 | 指标 | 易读结果 | 这项数据说明什么 |\n| --- | --- | --- | --- | --- |\n":"| 模型 | 指标 | 易读结果 | 这项数据说明什么 |\n| --- | --- | --- | --- |\n");
        for(JsonNode r:d.path("results")) {
            String model="模型版本 "+cell(r.path("modelVersionId"));
            for(JsonNode m:d.path("models"))if(m.path("versionId").equals(r.path("modelVersionId")) && has(m.path("metadata").path("modelName"))) {
                model=cell(m.path("metadata").path("modelName"));
                if(has(m.path("metadata").path("version")))model+=" "+cell(m.path("metadata").path("version"));
            }
            for(var score:r.path("overallScores").properties()) {
                out.append("| ").append(model).append(" | ");
                if(counts)out.append(r.path("evaluatedSampleCount").asInt(0)>0?cell(r.path("evaluatedSampleCount")):"—").append(" | ");
                JsonNode fact=null;
                for(JsonNode f:r.path("metricFacts"))if(f.path("key").asText().equals(score.getKey())){fact=f;break;}
                out.append(fact==null?metricLabel(score.getKey()):cell(fact.path("label"))).append(" | ")
                        .append(fact==null?metric(score.getKey(),score.getValue()):cell(fact.path("displayValue"))).append(" | ")
                        .append(fact==null?"按实际指标定义解读":cell(fact.path("meaning"))).append(" |\n");
            }
            if(r.path("categoryScores").isObject() && !r.path("categoryScores").isEmpty())out.append("\n分组结果：").append(cell(r.path("categoryScores"))).append("\n\n");
        }
        out.append("\n## 四、指标之间的关系与使用意义\n\n");
        for(JsonNode f:analysis.path("findings"))out.append(paragraph(f)).append("\n\n");
        int chapter=5;
        if(!analysis.path("risks").isEmpty()) {
            out.append("## ").append(chapterName(chapter++)).append("、实际使用时的关注点\n\n");
            for(JsonNode r:analysis.path("risks"))out.append("- **").append(cell(r.path("title"))).append("**：").append(paragraph(r)).append("\n");
        }
        out.append("\n## ").append(chapterName(chapter++)).append("、改进优先级与验证方法\n\n");
        for(JsonNode a:analysis.path("recommendations"))out.append("### ").append(cell(a.path("action"))).append("\n\n").append(cell(a.path("reason"))).append("\n\n验证方式：").append(cell(a.path("verification"))).append("\n\n");
        out.append("## ").append(chapterName(chapter)).append("、适用范围与下一步\n\n").append(paragraph(analysis.path("conclusion"))).append("\n");
        return out.toString();
    }
    private static String chapterName(int n){return switch(n){case 5->"五";case 6->"六";case 7->"七";default->String.valueOf(n);};}
    private static boolean has(JsonNode node){return !node.isMissingNode() && !node.isNull() && !(node.isTextual() && node.asText().isBlank());}
    private static String metricLabel(String key) {
        return switch(key){case "top1_acc","accuracy_top1","metrics/accuracy_top1"->"Top-1 准确率";case "top5_acc","accuracy_top5","metrics/accuracy_top5"->"Top-5 准确率";case "speed_inference"->"推理阶段测量值";case "speed_preprocess"->"预处理阶段测量值";case "speed_postprocess"->"后处理阶段测量值";default->escape(key);};
    }
    private static String metric(String key,JsonNode value) {
        if(Set.of("top1_acc","top5_acc","accuracy_top1","accuracy_top5","metrics/accuracy_top1","metrics/accuracy_top5").contains(key) && value.isNumber() && value.asDouble()>=0 && value.asDouble()<=1)
            return value.asText()+"（"+value.decimalValue().multiply(BigDecimal.valueOf(100)).setScale(4,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+"%）";
        return cell(value);
    }
    private static String paragraph(JsonNode node){return cell(node.path("text"));}
    private static String citations(JsonNode node){List<String> ids=new ArrayList<>();node.path("evidence").forEach(x->ids.add(cell(x)));return " ["+String.join("、",ids)+"]";}
    private static void row(StringBuilder out,String name,JsonNode value){if(!has(value))return;out.append("| ").append(name).append(" | ").append(cell(value)).append(" |\n");}
    private static String cell(JsonNode value){return value.isMissingNode() || value.isNull() || value.isTextual() && value.asText().isBlank()?"未提供":escape(value.isValueNode()?value.asText():value.toString());}
    private static String escape(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("|","\\|").replace("\r"," ").replace("\n"," ").replace("`","\\`").replace("*","\\*").replace("[","\\[").replace("]","\\]");}
}
