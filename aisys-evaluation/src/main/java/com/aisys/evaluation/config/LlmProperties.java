package com.aisys.evaluation.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/** 评测报告模型配置；providers 按列表顺序尝试，未设置列表时兼容原有单模型配置。 */
@ConfigurationProperties(prefix = "aisys.llm")
public record LlmProperties(
        String url,
        String apiKey,
        @DefaultValue("Qwen/Qwen2.5-7B-Instruct") String model,
        @DefaultValue("600") int timeoutSeconds,
        @DefaultValue("8192") int maxTokens,
        List<Provider> providers) {

    public List<Provider> candidates() {
        if (providers != null && !providers.isEmpty()) {
            return providers;
        }
        return List.of(new Provider("legacy", url, apiKey, model, timeoutSeconds, maxTokens, true, false));
    }

    public record Provider(
            String name,
            String url,
            String apiKey,
            String model,
            @DefaultValue("120") int timeoutSeconds,
            @DefaultValue("8192") int maxTokens,
            @DefaultValue("true") boolean enabled,
            @DefaultValue("false") boolean requireApiKey) {

        public String cleanModel() {
            return model == null ? "" : model.strip().replaceAll("^\"+|\"+$", "");
        }

        public String label() {
            return name == null || name.isBlank() ? cleanModel() : name;
        }
    }
}
