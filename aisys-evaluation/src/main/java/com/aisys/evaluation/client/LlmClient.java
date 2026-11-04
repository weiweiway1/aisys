package com.aisys.evaluation.client;

import com.aisys.evaluation.config.LlmProperties;
import com.aisys.evaluation.config.LlmProperties.Provider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Ollama / OpenAI 兼容客户端：每个候选只尝试一次，失败后使用列表中的下一个。 */
@Service
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private final LlmProperties properties;
    private final HttpClient httpClient;

    @Autowired
    public LlmClient(LlmProperties properties) {
        this(properties, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    LlmClient(LlmProperties properties, HttpClient httpClient) {
        this.properties = properties;
        this.httpClient = httpClient;
    }

    public Completion generate(String systemPrompt, String userPrompt) {
        List<String> failures = new ArrayList<>();
        for (Provider provider : properties.candidates()) {
            if (!provider.enabled()) {
                continue;
            }
            if (provider.requireApiKey() && (provider.apiKey() == null || provider.apiKey().isBlank())) {
                log.info("[ReportGen] 跳过未填写 API Key 的模型 provider={}", provider.label());
                continue;
            }
            try {
                Completion result = call(provider, systemPrompt, userPrompt);
                log.info("[ReportGen] LLM 成功 provider={} model={}", provider.label(), result.model());
                return result;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("LLM 调用被中断", e);
            } catch (Exception e) {
                // 不记录供应商原始响应或异常正文，避免将 Key / 提示词带入日志和错误页面。
                String reason = e instanceof CallFailure ? e.getMessage()
                        : e instanceof HttpTimeoutException ? "请求超时" : e.getClass().getSimpleName();
                failures.add(provider.label() + ": " + reason);
                log.warn("[ReportGen] LLM 失败，尝试后续模型 provider={} reason={}", provider.label(), reason);
            }
        }
        if (failures.isEmpty()) {
            throw new IllegalStateException("没有可用的 LLM 配置，请检查 aisys.llm.providers 的启用状态、API Key 或原有 aisys.llm.url");
        }
        throw new IllegalStateException("所有 LLM 调用失败：" + String.join("；", failures));
    }

    private Completion call(Provider provider, String systemPrompt, String userPrompt) throws Exception {
        if (provider.url() == null || provider.url().isBlank() || provider.cleanModel().isBlank()) {
            throw new CallFailure("缺少 URL 或模型名");
        }
        if (provider.timeoutSeconds() <= 0 || provider.maxTokens() <= 0) {
            throw new CallFailure("超时秒数和 token 上限必须大于 0");
        }
        URI endpoint = endpoint(provider.url());
        boolean ollama = endpoint.getPath().endsWith("/api/generate");
        ObjectNode body = JSON.createObjectNode();
        body.put("model", provider.cleanModel());
        body.put("stream", false);
        if (ollama) {
            body.put("system", systemPrompt);
            body.put("prompt", userPrompt);
            ObjectNode options = body.putObject("options");
            options.put("temperature", 0.0);
            options.put("num_predict", provider.maxTokens());
        } else {
            body.put("temperature", 0.0);
            body.put("max_tokens", provider.maxTokens());
            body.putArray("messages").addObject().put("role", "system").put("content", systemPrompt);
            body.withArray("messages").addObject().put("role", "user").put("content", userPrompt);
        }

        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(provider.timeoutSeconds()))
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (provider.apiKey() != null && !provider.apiKey().isBlank()) {
            request.header("Authorization", "Bearer " + provider.apiKey().strip());
        }
        log.info("[ReportGen] 调用 LLM provider={} model={} mode={} timeout={}s",
                provider.label(), provider.cleanModel(), ollama ? "ollama" : "openai", provider.timeoutSeconds());
        HttpResponse<String> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new CallFailure("HTTP " + response.statusCode());
        }
        JsonNode root = JSON.readTree(response.body());
        if (root == null || root.hasNonNull("error")) {
            throw new CallFailure("响应为空或包含错误");
        }
        JsonNode content = ollama ? root.path("response")
                : root.path("choices").path(0).path("message").path("content");
        if (!content.isTextual() || content.asText().isBlank()) {
            throw new CallFailure("响应缺少有效正文");
        }
        String actualModel = root.path("model").asText("");
        return new Completion(content.asText(), actualModel.isBlank() ? provider.cleanModel() : actualModel);
    }

    /** 接受服务根地址、/v1 地址或完整接口地址，避免重复拼接 /v1。 */
    static URI endpoint(String rawUrl) throws URISyntaxException {
        URI uri = URI.create(rawUrl.strip());
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null) {
            throw new CallFailure("URL 必须是有效的 HTTP(S) 地址");
        }
        String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
        if (!path.endsWith("/api/generate") && !path.endsWith("/chat/completions")) {
            path += path.endsWith("/v1") ? "/chat/completions" : "/v1/chat/completions";
        }
        return new URI(uri.getScheme(), uri.getAuthority(), path, uri.getQuery(), null);
    }

    public record Completion(String content, String model) {}

    private static class CallFailure extends RuntimeException {
        CallFailure(String message) {
            super(message);
        }
    }
}
