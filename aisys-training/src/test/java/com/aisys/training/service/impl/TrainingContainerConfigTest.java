package com.aisys.training.service.impl;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class TrainingContainerConfigTest {
 @Test void requiredSplitAndArchiveOptionsReachTraining() {
  var env=TrainingContainerConfig.environment(Map.of("datasetMount","root","evalSplit","test","zipFilenameEncoding","gb18030","untrustedEnv","ignore"));
  assertEquals(Map.of("AISYS_DATASET_MOUNT","root","AISYS_EVAL_SPLIT","test","AISYS_ZIP_FILENAME_ENCODING","gb18030"),env);
 }
 @Test void unsupportedOptionsFailBeforeDispatch() {
  assertThrows(IllegalArgumentException.class,()->TrainingContainerConfig.environment(Map.of("datasetMount","all")));
  assertThrows(IllegalArgumentException.class,()->TrainingContainerConfig.environment(Map.of("evalSplit","test")));
 }
}
