package com.aisys.evaluation.report;

import java.math.*;
import java.util.*;
import static com.aisys.evaluation.report.ReportEvidenceService.map;

/** 由明确的指标定义组织读数说明；原值保留，单位只取配置，不从字段名猜测。 */
public final class ReportMetricExplainer {
    private ReportMetricExplainer() {}
    public static List<Map<String,Object>> describe(Map<String,Object> result,Object definitions) {
        List<Map<String,Object>> facts=new ArrayList<>();
        if(result.get("overallScores") instanceof Map<?,?> scores)for(var e:scores.entrySet()) {
            if(!(e.getValue() instanceof Number n))continue;
            String key=String.valueOf(e.getKey()),canonical=ReportAnalysisPlanner.canonical(key);
            Map<?,?> def=definition(definitions,key);
            String label=Objects.toString(def.get("label"),key),meaning=Objects.toString(def.get("definition"),""),unit=Objects.toString(def.get("unit"),"");
            String display=number(n.doubleValue()),reading=Objects.toString(def.get("reading"),"");
            String normalization=Objects.toString(def.get("normalization"),"");
            String suffix=switch(normalization){case "per_image"->"/张";case "per_batch"->"/批";case "per_sample"->"/样本";case "per_sequence"->"/序列";case "per_window"->"/窗口";case "per_step"->"/步";default->"";};
            if(Set.of("top1_acc","top5_acc","accuracy").contains(canonical) && n.doubleValue()>=0 && n.doubleValue()<=1) {
                display=decimal(n.doubleValue()*100,2)+"%";
                if(canonical.equals("top1_acc")) {
                    label="首选预测准确率（Top-1）";meaning="模型只给一个答案时，预测正确的比例。";
                    reading="按比例理解，相当于每 100 次预测约 "+decimal(n.doubleValue()*100,1)+" 次首选正确；这是比例换算，不是本次样本计数。";
                } else if(canonical.equals("top5_acc")) {
                    label="前五候选覆盖率（Top-5）";meaning="真实类别出现在前五个候选中的比例。";
                    reading="候选清单能帮助复核，但不能把这项覆盖率当成只给一个答案时的准确率。";
                } else {label="准确率";meaning="预测正确的比例。";reading="用来观察总体正确性，具体使用时还应关注不同样本分组。";}
            } else if(unit.equals("ms")) {
                double value=n.doubleValue();
                if(value>=0 && value<0.1)display=number(value*1000)+" 微秒"+suffix;
                else display=number(value)+" 毫秒"+suffix;
                if(reading.isBlank())reading="这是测试条件下的平均阶段耗时，可用于同条件下的后续对比。";
            } else if(!unit.isBlank())display+=" "+unit+suffix;
            if(meaning.isBlank())meaning=canonicalMeaning(canonical,key);
            if(reading.isBlank())reading="结合这项指标的定义及实际使用场景比较，保留其原始统计口径。";
            facts.add(map("key",key,"label",label,"rawValue",e.getValue(),"rawUnit",unit,"normalization",normalization,
                    "displayValue",display,"meaning",meaning,"reading",reading,"definitionSource",def.get("source")));
        }
        return facts;
    }
    public static List<String> relationships(List<Map<String,Object>> facts) {
        Map<String,Map<String,Object>> index=new LinkedHashMap<>();for(var f:facts)index.put(String.valueOf(f.get("key")),f);
        List<String> notes=new ArrayList<>();
        var first=facts.stream().filter(f->ReportAnalysisPlanner.canonical(String.valueOf(f.get("key"))).equals("top1_acc")).findFirst();
        var fifth=facts.stream().filter(f->ReportAnalysisPlanner.canonical(String.valueOf(f.get("key"))).equals("top5_acc")).findFirst();
        if(first.isPresent() && fifth.isPresent()) {
            double a=((Number)first.get().get("rawValue")).doubleValue(),b=((Number)fifth.get().get("rawValue")).doubleValue();
            if(a>=0 && b<=1 && b>a)notes.add("首选准确率与前五候选覆盖率相差 "+decimal((b-a)*100,2)+" 个百分点。真实类别进入候选清单的比例更高，说明直接使用首选答案和人工查看候选清单应分开评价；这不能单独证明过拟合或未来表现。");
        }
        var stages=List.of("speed_inference","speed_preprocess","speed_postprocess");
        if(stages.stream().allMatch(k->index.containsKey(k) && "ms".equals(index.get(k).get("rawUnit")) && "per_image".equals(index.get(k).get("normalization")))) {
            double sum=stages.stream().mapToDouble(k->((Number)index.get(k).get("rawValue")).doubleValue()).sum();
            double inference=((Number)index.get("speed_inference").get("rawValue")).doubleValue();
            if(sum>0)notes.add("这三项阶段平均耗时合计约 "+number(sum)+" 毫秒/张，其中模型推理约占 "+decimal(inference/sum*100,2)+"%。就这三项记录而言，主要耗时集中在模型计算；它们不等同于从读取图片到返回结果的完整请求耗时，也不直接代表实际吞吐量。");
        }
        return notes;
    }
    static Map<?,?> definition(Object definitions,String key) {
        if(definitions instanceof Map<?,?> m) {
            if(m.get(key) instanceof Map<?,?> d)return d;
            if(m.containsKey("metrics"))return definition(m.get("metrics"),key);
        }
        if(definitions instanceof List<?> list)for(Object row:list)if(row instanceof Map<?,?> m && (key.equals(m.get("name")) || key.equals(m.get("key"))))return m;
        return Map.of();
    }
    static String number(double value) {
        if(!Double.isFinite(value))return String.valueOf(value);
        return BigDecimal.valueOf(value).round(new MathContext(4,RoundingMode.HALF_UP)).stripTrailingZeros().toPlainString();
    }
    static String decimal(double value,int scale){return BigDecimal.valueOf(value).setScale(scale,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();}
    private static String canonicalMeaning(String k,String raw) {
        return switch(k) {
            case "mae"->"预测值与真实值之间绝对误差的平均水平。";
            case "rmse"->"对较大误差更敏感的综合误差指标。";
            case "mape"->"相对于真实值的平均误差比例；真实值接近零时要谨慎解读。";
            case "precision"->"判断为目标类别的结果中，实际判断正确的比例。";
            case "recall"->"实际目标中被识别出来的比例。";
            case "f1"->"综合反映 Precision 与 Recall 的平衡。";
            case "map50","map50_95"->"衡量目标检测定位与类别识别的综合精度。";
            default->raw+" 是本次记录的评测指标，按配置的含义和统计口径解读。";
        };
    }
}
