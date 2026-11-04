package com.aisys.resource.mq;

import com.aisys.resource.mq.ResourceMessages.TaskStatusMessage;
import java.util.LinkedHashMap;
import java.util.Map;

/** Reads both current data.result.result and older data.result payloads. */
final class EvaluationResultPayload {
    private EvaluationResultPayload() {}

    static void apply(TaskStatusMessage message, Map<String, Object> data) {
        if (data == null || !"completed".equalsIgnoreCase(message.getStatus())) return;
        Map<String, Object> payload = map(data.get("result"));
        if (payload == null) return;
        Map<String, Object> nested = map(payload.get("result"));
        if (nested != null) payload = nested;
        Map<String, Object> metrics = map(payload.get("metrics"));
        if (metrics == null) metrics = payload; // legacy flat scalar metrics
        Map<String, Object> scores = new LinkedHashMap<>();
        metrics.forEach((key, value) -> {
            if (value instanceof Number number && Double.isFinite(number.doubleValue())
                    && !METADATA_KEYS.contains(key)) scores.put(key, value);
        });
        message.setOverallScores(scores.isEmpty() ? null : scores);
        message.setCategoryScores(map(first(payload, data, "categoryScores")));
        Object count = first(payload, data, "sampleCount");
        if (count instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= Integer.MAX_VALUE
                && n.doubleValue() == n.intValue()) message.setSampleCount(n.intValue());
        Object detail = first(payload, data, "detailPath");
        message.setDetailPath(detail == null ? null : String.valueOf(detail));
    }

    private static final java.util.Set<String> METADATA_KEYS = java.util.Set.of("sampleCount", "classCount", "progress");

    private static Object first(Map<String, Object> payload, Map<String, Object> data, String key) {
        return payload.get(key) != null ? payload.get(key) : data.get(key);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }
}
