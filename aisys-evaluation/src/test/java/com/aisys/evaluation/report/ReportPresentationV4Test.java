package com.aisys.evaluation.report;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ReportPresentationV4Test {
    @Test void entireReportLeadsWithTakeawayAndExplainsEveryActualMetric() throws Exception {
        Map<String,Object> result=ReportEvidenceService.map("source","R9","modelVersionId",17,"overallScores",Map.of("top1_acc",.8,"top5_acc",.95,"speed_inference",.98,"speed_preprocess",.0004,"speed_postprocess",.00005));
        var def=Map.of("unit","ms","normalization","per_image","label","平均阶段耗时","definition","每张图的阶段平均耗时。");
        Map<String,Object> defs=Map.of("speed_inference",def,"speed_preprocess",def,"speed_postprocess",def);
        result.put("metricDefinitions",defs);var facts=ReportMetricExplainer.describe(result,defs);result.put("metricFacts",facts);result.put("supportedRelationships",ReportMetricExplainer.relationships(facts));
        var draft=ReportAnalysisPlanner.build(List.of(result),List.of(),defs);
        Map<String,Object> evidence=ReportEvidenceService.map("task",Map.of("source","T8","name","任务"),"results",List.of(result),"analysisDraft",draft);
        var engine=new ReportPromptEngine();var answer=engine.validate(new ObjectMapper().writeValueAsString(draft),evidence);String md=engine.render(evidence,answer);
        assertTrue(md.indexOf("先看整体判断")<md.indexOf("评测对象与数据范围"));assertTrue(md.contains("这项数据说明什么"));
        assertTrue(md.contains("微秒/张"));assertFalse(md.contains("E-"));assertTrue(md.contains("15 个百分点"));
        assertTrue(md.contains("不等同于"));assertTrue(md.contains("改进优先级与验证方法"));assertFalse(md.contains("所属项目"));
        for(var fact:facts)assertTrue(md.contains(fact.get("meaning").toString()));
    }
}
