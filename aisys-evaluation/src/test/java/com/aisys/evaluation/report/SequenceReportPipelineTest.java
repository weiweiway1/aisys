package com.aisys.evaluation.report;

import com.aisys.common.core.response.ApiResponse;
import com.aisys.evaluation.client.*;
import com.aisys.evaluation.entity.*;
import com.aisys.evaluation.mapper.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 使用序列任务夹具走数据关联、提纲、提示词、校验、渲染全流程，不创建平台假评测。 */
class SequenceReportPipelineTest {
    Map<String,Object> evidence(String name,Map<String,Object> scores,Map<String,Object> definitions,boolean forecasting) throws Exception {
        var models=mock(ModelClient.class);var datasets=mock(DatasetClient.class);
        when(models.getVersionById(303L)).thenReturn(ApiResponse.success(Map.of("modelName",name,"version","v2","taskType","time_series","framework","PyTorch",
                "modelDescription",forecasting?"输入窗口32步，预测未来4步的温度变化。":"对连续记录中的窗口进行状态分类。",
                "config",Map.of("metricDefinitions",definitions))));
        when(datasets.getVersionById(404L)).thenReturn(ApiResponse.success(Map.of("datasetName","设备序列","version","v1","taskType","time_series","format","csv","datasetDescription","按原始采集记录和时间区间划分的设备序列。")));
        var service=new ReportEvidenceService(mock(EvaluationTaskMapper.class),mock(EvaluationResultMapper.class),mock(EvaluationSubtaskMapper.class),mock(BenchmarkMapper.class),mock(ReportProjectMapper.class),models,datasets);
        var task=new EvaluationTask();task.setId(202L);task.setName("序列模型评测");task.setModelVersionIds("[303]");
        var benchmark=new Benchmark();benchmark.setId(101L);benchmark.setDatasetVersionIds("[404]");
        var result=new EvaluationResult();result.setId(505L);result.setModelVersionId(303L);result.setSampleCount(100);result.setOverallScores(new ObjectMapper().writeValueAsString(scores));
        return service.assemble(new ReportEvidenceService.Snapshot(task,benchmark,null,List.of(result),List.of()));
    }
    String report(Map<String,Object> data) throws Exception {
        var engine=new ReportPromptEngine();var validated=engine.validate(new ObjectMapper().writeValueAsString(data.get("analysisDraft")),data);
        return engine.render(data,validated);
    }
    @Test void lstmForecastKeepsDeclaredUnitsWindowsAndTemporalValidation() throws Exception {
        var defs=Map.<String,Object>of("MAE",Map.of("unit","℃","label","平均绝对误差"),"RMSE",Map.of("unit","℃","label","均方根误差"),"inference_time",Map.of("unit","ms","normalization","per_sequence","label","序列平均计算耗时"));
        var data=evidence("LSTM",Map.of("MAE",1.25,"RMSE",2.4,"inference_time",20),defs,true);var md=report(data);
        assertTrue(md.contains("1.25 ℃"));assertTrue(md.contains("20 毫秒/序列"));assertTrue(md.contains("输入窗口32步"));
        assertTrue(md.contains("预测步长"));assertTrue(md.contains("按时间顺序"));assertFalse(md.contains("Top-5"));assertFalse(md.contains("/张"));
        assertEquals(3,((List<?>)((List<Map<String,Object>>)data.get("results")).getFirst().get("metricFacts")).size());
    }
    @Test void sequenceClassificationDoesNotAssumeForecastingOrTop5() throws Exception {
        var data=evidence("LSTM-classifier",Map.of("accuracy",.9,"macro_f1",.85),Map.of(),false);var md=report(data);
        assertTrue(md.contains("90%"));assertFalse(md.contains("Top-5"));assertFalse(md.contains("预测步长"));assertFalse(md.contains("模型计算平均耗时"));
        assertTrue(md.contains("原始记录"));
    }
    @Test void architectureNameDoesNotSelectReportLogic() throws Exception {
        var a=evidence("LSTM",Map.of("MAE",1.2),Map.of(),true);var b=evidence("GRU",Map.of("MAE",1.2),Map.of(),true);
        assertEquals(((List<Map<String,Object>>)a.get("results")).getFirst().get("metricFacts"),((List<Map<String,Object>>)b.get("results")).getFirst().get("metricFacts"));
        assertEquals(a.get("requiredFindings"),b.get("requiredFindings"));
    }
    @Test void customSequenceMetricUsesDeclaredMeaning() throws Exception {
        var data=evidence("SequenceNet",Map.of("custom_stability",.42),Map.of("custom_stability",Map.of("label","轨迹稳定性","definition","用户配置的轨迹一致性度量。","unit","score")),false);
        var md=report(data);assertTrue(md.contains("轨迹稳定性"));assertTrue(md.contains("轨迹一致性"));assertFalse(md.contains("Top-1"));assertFalse(md.contains("毫秒/张"));
    }
}
