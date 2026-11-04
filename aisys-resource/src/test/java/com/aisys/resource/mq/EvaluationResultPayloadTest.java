package com.aisys.resource.mq;

import com.aisys.resource.dto.TaskDtos.TaskCommandMessage;
import com.aisys.resource.mq.ResourceMessages.TaskStatusMessage;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class EvaluationResultPayloadTest {
    @Test
    void readsMetricsAndSampleCountAtSameNestedLevel() {
        var payload = Map.<String, Object>of("metrics", Map.of("top1_acc", 0.8, "top5_acc", 0.99),
                "sampleCount", 3000, "categoryScores", Map.of("engine", 0.8), "detailPath", "results/test.json");
        for (var result : java.util.List.of(payload, Map.<String, Object>of("type", "result", "status", "completed", "result", payload))) {
            TaskStatusMessage m = new TaskStatusMessage();
            m.setStatus("completed");
            EvaluationResultPayload.apply(m, Map.of("result", result));
            assertEquals(Map.of("top1_acc", 0.8, "top5_acc", 0.99), m.getOverallScores());
            assertEquals(3000, m.getSampleCount());
            assertEquals(Map.of("engine", 0.8), m.getCategoryScores());
            assertEquals("results/test.json", m.getDetailPath());
        }
    }

    @Test
    void failedResultsDoNotPublishScoresAndLegacyTopLevelCountStillWorks() {
        TaskStatusMessage m = new TaskStatusMessage();
        m.setStatus("failed");
        var data = Map.<String, Object>of("result", Map.of("metrics", Map.of("top1_acc", 1)), "sampleCount", 3000);
        EvaluationResultPayload.apply(m, data);
        assertNull(m.getOverallScores());
        assertNull(m.getSampleCount());
        m.setStatus("completed");
        EvaluationResultPayload.apply(m, data);
        assertEquals(3000, m.getSampleCount());
    }

    @Test
    void resourceCommandDeserializationPreservesWhitelistedEnvironment() throws Exception {
        var command = new ObjectMapper().readValue("""
                {"taskType":"EVALUATION","taskId":2,"env":{
                "AISYS_DATASET_MOUNT":"root","AISYS_EVAL_SPLIT":"test","AISYS_ZIP_FILENAME_ENCODING":"gb18030"}}
                """, TaskCommandMessage.class);
        assertEquals("root", command.env().get("AISYS_DATASET_MOUNT"));
        assertEquals("test", command.env().get("AISYS_EVAL_SPLIT"));
        assertEquals("gb18030", command.env().get("AISYS_ZIP_FILENAME_ENCODING"));
    }
}
