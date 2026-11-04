package com.aisys.evaluation.service.impl;

import com.aisys.evaluation.mq.EvaluationCommandMessage;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class EvaluationContainerConfigTest {
    @Test
    void explicitVersionOptionsAppearInSerializedDispatchEnvironment() throws Exception {
        var env = EvaluationContainerConfig.environment(Map.of(
                "imageName", "yolo:v1-fix1", "datasetMount", "root",
                "evalSplit", "test", "zipFilenameEncoding", "gb18030", "arbitrary", "ignored"));
        EvaluationCommandMessage message = new EvaluationCommandMessage();
        message.setEnv(env);
        var mapper = new ObjectMapper();
        var json = mapper.readTree(mapper.writeValueAsString(message)).get("env");
        assertEquals("root", json.get("AISYS_DATASET_MOUNT").asText());
        assertEquals("test", json.get("AISYS_EVAL_SPLIT").asText());
        assertEquals("gb18030", json.get("AISYS_ZIP_FILENAME_ENCODING").asText());
        assertEquals(3, json.size());
    }

    @Test
    void oldVersionsStayUnchangedAndInvalidOptionsFailBeforeDispatch() {
        assertTrue(EvaluationContainerConfig.environment(Map.of("imageName", "old:v1")).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> EvaluationContainerConfig.environment(Map.of("evalSplit", "test")));
        assertThrows(IllegalArgumentException.class, () -> EvaluationContainerConfig.environment(Map.of("datasetMount", "typo")));
        assertThrows(IllegalArgumentException.class, () -> EvaluationContainerConfig.environment(Map.of("datasetMount", "root", "evalSplit", "train")));
        assertThrows(IllegalArgumentException.class, () -> EvaluationContainerConfig.environment(Map.of("zipFilenameEncoding", "guess")));
    }
}
