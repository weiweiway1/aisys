package com.aisys.evaluation.service.impl;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Explicit model-version options; arbitrary config keys are never injected into containers. */
final class EvaluationContainerConfig {
    private EvaluationContainerConfig() {}

    static Map<String, String> environment(Map<?, ?> config) {
        Map<String, String> env = new LinkedHashMap<>();
        option(config, env, "datasetMount", "AISYS_DATASET_MOUNT", Set.of("legacy", "root"));
        option(config, env, "evalSplit", "AISYS_EVAL_SPLIT", Set.of("val", "test"));
        option(config, env, "zipFilenameEncoding", "AISYS_ZIP_FILENAME_ENCODING", Set.of("gb18030"));
        if (env.containsKey("AISYS_EVAL_SPLIT") && !"root".equals(env.get("AISYS_DATASET_MOUNT"))) {
            throw new IllegalArgumentException("evalSplit requires datasetMount=root");
        }
        return env;
    }

    private static void option(Map<?, ?> config, Map<String, String> env, String key, String variable, Set<String> allowed) {
        Object value = config.get(key);
        if (value == null) return;
        if (!(value instanceof String text) || !allowed.contains(text)) {
            throw new IllegalArgumentException("Invalid model config " + key + ": " + value + "; allowed=" + allowed);
        }
        env.put(variable, (String) value);
    }
}
