package com.aisys.evaluation.report;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReportAnalysisPlannerTest {
    Map<String,Object> result(long id,Map<String,Object> scores) {
        return ReportEvidenceService.map("source","R"+id,"modelVersionId",id,"overallScores",scores);
    }
    @Test void top1AloneDoesNotInventTop5OrRuntimeStages() {
        var plan=ReportAnalysisPlanner.build(List.of(result(50,Map.of("top1_acc",0.7))),List.of(),null);
        assertFalse(plan.toString().contains("Top-5"));assertFalse(plan.toString().contains("前五"));
        assertFalse(plan.toString().contains("运行测量"));
    }
    @Test void regressionDoesNotReceiveClassificationConclusions() {
        var plan=ReportAnalysisPlanner.build(List.of(result(91,Map.of("MAE",1.2,"RMSE",1.9))),List.of(),null);
        String text=plan.toString();assertTrue(text.contains("绝对误差"));assertTrue(text.contains("较大误差"));
        assertFalse(text.contains("首选"));assertFalse(text.contains("候选"));assertFalse(text.contains("Top-"));
    }
    @Test void detectionAndMultipleModelsKeepTheirOwnMetrics() {
        var plan=ReportAnalysisPlanner.build(List.of(result(71,Map.of("mAP50",0.6,"precision",0.8,"recall",0.5)),
                result(99,Map.of("MAE",2.0))),List.of(),null);
        var rows=(List<Map<String,Object>>)plan.get("findings");assertEquals(2,rows.size());
        assertEquals(List.of("R71"),rows.get(0).get("evidence"));assertEquals(List.of("R99"),rows.get(1).get("evidence"));
        assertTrue(rows.get(0).get("text").toString().contains("IoU"));assertFalse(rows.get(1).get("text").toString().contains("IoU"));
    }
    @Test void customDefinitionAndAllDatasetReferencesSurvive() {
        var plan=ReportAnalysisPlanner.build(List.of(result(123,Map.of("energy_score",0.4))),
                List.of(Map.of("source","D8"),Map.of("source","D9")),Map.of("energy_score",Map.of("unit","J","description","每次推理能耗")));
        assertTrue(plan.toString().contains("每次推理能耗"));assertTrue(plan.toString().contains("D8"));assertTrue(plan.toString().contains("D9"));
        assertFalse(plan.toString().contains("Top-5"));
    }
    @Test void precisionAndRecallRespectDeclaredDetectionTask() {
        var r=result(88,Map.of("precision",0.8,"recall",0.6));r.put("taskType","object_detection");
        var plan=ReportAnalysisPlanner.build(List.of(r),List.of(),null);
        assertTrue(plan.get("summary").toString().contains("目标检测"));
        assertFalse(plan.get("summary").toString().contains("分类识别"));
    }
    @Test void latencyOnlyDoesNotInventPreprocessingOrPostprocessingMeasurements() {
        var plan=ReportAnalysisPlanner.build(List.of(result(111,Map.of("latency_p95",12))),List.of(),null);
        assertTrue(plan.toString().contains("运行"));assertFalse(plan.toString().contains("预处理和后处理"));
    }
}
