package com.aisys.evaluation.report;

import java.util.*;
import static com.aisys.evaluation.report.ReportEvidenceService.map;

/** 根据实际指标建立分析提纲；与任务 ID、模型名和具体数据集解耦。 */
public final class ReportAnalysisPlanner {
    private ReportAnalysisPlanner() {}
    private static final Map<String,String> MEANINGS=Map.ofEntries(
            Map.entry("top1_acc","Top-1 可以理解为模型只给一个答案时，答对的比例。它更贴近直接使用模型首选结果的情况。"),
            Map.entry("top5_acc","Top-5 看的是把答案放进前五个备选后，能否找到正确类别，适合了解候选复核的作用。"),
            Map.entry("accuracy","准确率反映整体预测正确的比例，应结合实际类别和使用场景解读。"),
            Map.entry("precision","Precision 反映预测为正或预测目标中被正确识别的比例，关注误报带来的影响。"),
            Map.entry("recall","Recall 反映实际正例或目标被识别的覆盖程度，关注漏识别带来的影响。"),
            Map.entry("f1","F1 综合反映 Precision 与 Recall 的平衡。"),
            Map.entry("map50","mAP50 反映指定 IoU 条件下的平均检测精度。"),
            Map.entry("map50_95","mAP50-95 综合反映多种 IoU 条件下的检测表现。"),
            Map.entry("mae","MAE 表示绝对误差的平均水平，用于分析预测偏差。"),
            Map.entry("rmse","RMSE 对较大误差更敏感，可与 MAE 对照分析误差分布。"),
            Map.entry("mape","MAPE 反映相对误差，应关注真实值接近零的样本对解释的影响。"),
            Map.entry("r2","R² 表示模型对目标变化的解释程度，应结合误差指标与样本范围解读。"));
    static String canonical(String key) {
        String k=key.toLowerCase(Locale.ROOT).replace("metrics/","");
        return switch(k) {
            case "accuracy_top1" -> "top1_acc";case "accuracy_top5" -> "top5_acc";
            case "f1_score","macro_f1","f1_macro" -> "f1";
            case "map@0.5","map_50","map50(b)" -> "map50";
            case "map@0.5:0.95","map_50_95","map50-95","map50-95(b)" -> "map50_95";
            case "r_squared","r2_score" -> "r2";default -> k;
        };
    }
    public static boolean runtime(String key) {
        String k=key.toLowerCase(Locale.ROOT);
        return k.startsWith("speed_") || k.contains("latency") || k.equals("throughput") || k.equals("inference_time");
    }
    public static Map<String,Object> build(List<Map<String,Object>> results,List<Map<String,Object>> datasets,Object definitions) {
        List<Map<String,Object>> findings=new ArrayList<>(), risks=new ArrayList<>(), recommendations=new ArrayList<>();
        Set<String> families=new LinkedHashSet<>(), allKeys=new LinkedHashSet<>();
        List<String> refs=new ArrayList<>();
        for(var r:results) {
            String source=String.valueOf(r.get("source"));refs.add(source);
            List<String> keys=new ArrayList<>(), notes=new ArrayList<>();
            if(r.get("overallScores") instanceof Map<?,?> scores)for(var e:scores.entrySet()) {
                if(!(e.getValue() instanceof Number))continue;
                String key=String.valueOf(e.getKey()), normalized=canonical(key);
                keys.add(key);allKeys.add(normalized);
                if(runtime(key))continue;
                notes.add(MEANINGS.getOrDefault(normalized,key+" 为本次实际产出的指标，应结合所配置的指标定义和使用场景解读。"));
                Object definition=definition(definitions,key);
                if(definition!=null)notes.add(key+" 的配置定义："+definition+"。");
            }
            boolean top1=keys.stream().map(ReportAnalysisPlanner::canonical).anyMatch("top1_acc"::equals);
            boolean top5=keys.stream().map(ReportAnalysisPlanner::canonical).anyMatch("top5_acc"::equals);
            if(top1 && top5)notes.add("直接采用一个答案和查看备选清单，是两种不同的用法，不能把两项准确率当成一回事。");
            if(keys.stream().anyMatch(ReportAnalysisPlanner::runtime))notes.add("这些运行记录可以留作后续对照。调整模型后，用相同输入、硬件和批量条件重新测量，再比较同一个字段。");
            if("object_detection".equals(r.get("taskType")) || keys.stream().map(ReportAnalysisPlanner::canonical).anyMatch(k->k.startsWith("map")))families.add("目标检测");
            else if(keys.stream().map(ReportAnalysisPlanner::canonical).anyMatch(k->Set.of("mae","rmse","mape","r2").contains(k)))families.add("预测误差");
            else if(top1 || top5 || "image_classification".equals(r.get("taskType")) || keys.stream().map(ReportAnalysisPlanner::canonical).anyMatch("accuracy"::equals))families.add("分类识别");
            else if(keys.stream().map(ReportAnalysisPlanner::canonical).anyMatch(k->Set.of("precision","recall","f1").contains(k)))families.add("识别质量");
            else if(!keys.isEmpty())families.add("自定义指标");
            if(r.get("metricFacts") instanceof List<?> facts && !facts.isEmpty()) {
                notes.clear();
                for(Object item:facts)if(item instanceof Map<?,?> f)notes.add(f.get("label")+"："+f.get("displayValue")+"。"+f.get("meaning")+f.get("reading"));
            }
            if(r.get("supportedRelationships") instanceof List<?> relations)relations.forEach(x->notes.add(String.valueOf(x)));
            findings.add(map("title","模型版本 "+r.get("modelVersionId")+" 的指标分析","metrics",keys,"evidence",List.of(source),"text",String.join("",notes)));
            if(top1 && top5)risks.add(map("title","首选预测与候选复核的使用边界","text","首选预测与候选覆盖反映不同使用方式。处理具体样本时应分别复核首选结果和候选类别。","evidence",List.of(source)));
        }
        if(refs.isEmpty())return map("findings",findings,"risks",risks,"recommendations",recommendations);
        String focus=families.isEmpty()?"实际产出指标":String.join("、",families);
        recommendations.add(map("priority","P1","action","按实际样本分组复核结果","reason","总体数字能说明整体情况；分组看一看，更容易知道哪些样本值得重点复核。",
                "verification","先按数据集已有分组抽取样本，用同一套指标比较各组结果，再逐个复核主要错误样本。","evidence",refs));
        boolean temporal=results.stream().anyMatch(r->"time_series".equals(r.get("taskType")));
        if(temporal)recommendations.add(map("priority","P2","action","按时间与原始记录检验划分方式","reason","连续序列的相邻窗口可能共享内容，验证时需要保持原始记录和时间边界清楚。",
                "verification",families.contains("预测误差")?"核对输入窗口、预测步长与时间划分，按时间顺序留出后续区间复测；检查标准化仅使用训练部分，避免重叠窗口跨集合共享信息。":"按原始记录、采集对象或采集批次分组复测，核对相邻窗口的交叉情况；若使用目标包含时间外推，再补充按时间留出的验证。","evidence",refs));
        if(!datasets.isEmpty() && !temporal)recommendations.add(map("priority","P2","action","检验独立采集数据的适用性","reason","数据集的构建与划分方式决定了当前结果所覆盖的条件。",
                "verification","核对数据集描述中的原始采集来源和划分边界，使用独立采集样本复测，保持模型、预处理和指标口径一致。","evidence",datasets.stream().map(d->String.valueOf(d.get("source"))).toList()));
        if(allKeys.stream().anyMatch(ReportAnalysisPlanner::runtime))recommendations.add(map("priority","P3","action","建立一致条件下的运行测量基线","reason","运行测量记录可作为后续迭代的对照。",
                "verification","固定硬件、输入尺寸及批量条件，核对字段测量定义，以同一字段进行重复测量和对比。","evidence",refs));
        List<String> conclusions=new ArrayList<>();
        for(var r:results) {
            if(r.get("supportedRelationships") instanceof List<?> rel && !rel.isEmpty())
                conclusions.add(Objects.toString(r.get("modelLabel"),"模型版本 "+r.get("modelVersionId"))+"："+String.valueOf(rel.getFirst()));
        }
        String takeaway=conclusions.isEmpty()?"这次评测主要看"+focus+"。结果需要结合模型用途和数据集代表的实际条件解读。":String.join("",conclusions);
        return map("summary",map("text",takeaway,"evidence",refs),
                "findings",findings,"risks",risks,"recommendations",recommendations,
                "conclusion",map("text","使用上先区分模型输出能支持哪一步判断，再按具体样本和独立采集场景验证。优先处理影响实际决策的问题；运行优化则沿用一致测试条件比较。","evidence",refs));
    }
    private static Object definition(Object definitions,String key) {
        if(definitions instanceof Map<?,?> map) {
            if(map.containsKey(key))return map.get(key);
            if(map.get("metrics")!=null)return definition(map.get("metrics"),key);
        }
        if(definitions instanceof List<?> rows)for(Object row:rows)if(row instanceof Map<?,?> m && (key.equals(m.get("name")) || key.equals(m.get("key"))))return row;
        return null;
    }
}
