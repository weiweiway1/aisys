package com.aisys.evaluation.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LlmPropertiesTest {

    @Test
    void bindsOrderedListAndAppliesDefaultsWithoutStartingApplication() {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of(
                "aisys.llm.url", "http://legacy",
                "aisys.llm.providers[0].name", "local",
                "aisys.llm.providers[0].url", "http://localhost:11434/api/generate",
                "aisys.llm.providers[0].model", "qwen2:latest",
                "aisys.llm.providers[1].name", "cloud",
                "aisys.llm.providers[1].url", "https://example.com/v1",
                "aisys.llm.providers[1].model", "free-model",
                "aisys.llm.providers[1].require-api-key", "true"));

        LlmProperties properties = new Binder(source).bind("aisys.llm", Bindable.of(LlmProperties.class)).get();

        assertEquals(2, properties.candidates().size());
        LlmProperties.Provider local = properties.candidates().get(0);
        assertEquals("local", local.name());
        assertTrue(local.enabled());
        assertFalse(local.requireApiKey());
        assertEquals(120, local.timeoutSeconds());
        assertEquals(8192, local.maxTokens());
        assertEquals("cloud", properties.candidates().get(1).name());
        assertTrue(properties.candidates().get(1).requireApiKey());
    }
}
