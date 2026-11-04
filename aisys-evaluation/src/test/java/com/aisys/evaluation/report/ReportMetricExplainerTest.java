package com.aisys.evaluation.report;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ReportMetricExplainerTest {
    Map<String,Object> result(){return ReportEvidenceService.map("overallScores",Map.of("top1_acc",.771667,"top5_acc",1.0,"speed_inference",.9806249383351922,"speed_preprocess",.00040456667193211615,"speed_postprocess",.00004808168644861629));}
    Map<String,Object> definitions(){var d=Map.of("unit","ms","normalization","per_image","label","阶段平均耗时","definition","验证器内部阶段平均每张图耗时。");return Map.of("speed_inference",d,"speed_preprocess",d,"speed_postprocess",d);}
    @Test void everyValueGetsReadableValueMeaningAndReading() {
        var facts=ReportMetricExplainer.describe(result(),definitions());assertEquals(5,facts.size());
        for(var f:facts){assertNotNull(f.get("rawValue"));assertFalse(f.get("meaning").toString().isBlank());assertFalse(f.get("reading").toString().isBlank());assertFalse(f.get("displayValue").toString().contains("E-"));}
        assertTrue(facts.stream().anyMatch(f->f.get("displayValue").equals("0.9806 毫秒/张")));
        assertTrue(facts.stream().anyMatch(f->f.get("displayValue").equals("0.4046 微秒/张")));
        assertTrue(facts.stream().anyMatch(f->f.get("displayValue").equals("0.04808 微秒/张")));
    }
    @Test void unitsAreNeverInferredFromSpeedKey() {
        var facts=ReportMetricExplainer.describe(result(),null);
        assertTrue(facts.stream().noneMatch(f->f.get("displayValue").toString().contains("秒")));
        assertTrue(ReportMetricExplainer.relationships(facts).stream().noneMatch(s->s.contains("平均耗时合计")));
    }
    @Test void crossMetricMathIncludesScopeAndDoesNotPromiseFps() {
        var notes=ReportMetricExplainer.relationships(ReportMetricExplainer.describe(result(),definitions())).toString();
        assertTrue(notes.contains("22.83 个百分点"));assertTrue(notes.contains("99.95%"));assertTrue(notes.contains("不等同于"));assertTrue(notes.contains("不直接代表实际吞吐量"));
    }
    @Test void incompatibleNormalizationPreventsAddingStageTimes() {
        var defs=new HashMap<>(definitions());defs.put("speed_inference",Map.of("unit","ms","normalization","per_batch"));
        var notes=ReportMetricExplainer.relationships(ReportMetricExplainer.describe(result(),defs));
        assertTrue(notes.stream().noneMatch(s->s.contains("平均耗时合计")));
    }
}
