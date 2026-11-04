package com.aisys.evaluation.client;

import com.aisys.evaluation.config.LlmProperties;
import com.aisys.evaluation.config.LlmProperties.Provider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LlmClientTest {

    private final HttpClient http = mock(HttpClient.class);

    @ParameterizedTest
    @CsvSource({
            "https://example.com, https://example.com/v1/chat/completions",
            "https://example.com/, https://example.com/v1/chat/completions",
            "https://example.com/v1/, https://example.com/v1/chat/completions",
            "https://example.com/v1/chat/completions, https://example.com/v1/chat/completions",
            "https://example.com/api/v1, https://example.com/api/v1/chat/completions",
            "https://example.com/custom/chat/completions/, https://example.com/custom/chat/completions",
            "http://localhost:11434/api/generate, http://localhost:11434/api/generate",
            "https://example.com/v1?api-version=1, https://example.com/v1/chat/completions?api-version=1"
    })
    void normalizesBaseUrlsAndFullEndpoints(String url, String expected) throws Exception {
        assertEquals(URI.create(expected), LlmClient.endpoint(url));
    }

    @Test
    void usesOllamaProtocolAndStopsAtFirstSuccess() throws Exception {
        HttpResponse<String> success = response(200, "{\"response\":\"本地报告\"}");
        when(http.<String>send(any(), any())).thenReturn(success);
        Provider local = new Provider("local", "http://localhost:11434/api/generate", "", "\"qwen2:latest\"",
                30, 4096, true, false);

        LlmClient.Completion result = client(local, cloud("backup")).generate("system", "user");

        assertEquals("本地报告", result.content());
        assertEquals("qwen2:latest", result.model());
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertTrue(request.getValue().headers().firstValue("Authorization").isEmpty());
        assertEquals(Duration.ofSeconds(30), request.getValue().timeout().orElseThrow());
        JsonNode body = body(request.getValue());
        assertEquals("qwen2:latest", body.path("model").asText());
        assertEquals("system", body.path("system").asText());
        assertEquals("user", body.path("prompt").asText());
        assertFalse(body.path("stream").asBoolean());
        assertEquals(4096, body.path("options").path("num_predict").asInt());
    }

    @Test
    void fallsBackAfterConnectionFailureTimeoutAndRateLimitAndRecordsActualModel() throws Exception {
        HttpResponse<String> limited = response(429, "quota exceeded");
        HttpResponse<String> success = response(200,
                "{\"model\":\"actual-free-model\",\"choices\":[{\"message\":{\"content\":\"云端报告\"}}]}");
        when(http.<String>send(any(), any()))
                .thenThrow(new ConnectException("offline"))
                .thenThrow(new HttpTimeoutException("slow"))
                .thenReturn(limited)
                .thenReturn(success);

        LlmClient.Completion result = client(cloud("local"), cloud("slow"), cloud("limited"), cloud("free"))
                .generate("system", "user");

        assertEquals("actual-free-model", result.model());
        assertEquals("云端报告", result.content());
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(4)).send(request.capture(), any());
        assertEquals(List.of("local", "slow", "limited", "free"), request.getAllValues().stream()
                .map(r -> r.uri().getHost()).toList());
        HttpRequest last = request.getValue();
        assertEquals("/api/v1/chat/completions", last.uri().getPath());
        assertEquals("Bearer test-key", last.headers().firstValue("Authorization").orElseThrow());
        JsonNode body = body(last);
        assertEquals("free-model", body.path("model").asText());
        assertEquals("system", body.path("messages").path(0).path("content").asText());
        assertEquals("user", body.path("messages").path(1).path("content").asText());
        assertEquals(8192, body.path("max_tokens").asInt());
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid json", "null", "{}", "{\"choices\":[]}",
            "{\"choices\":[{\"message\":{\"content\":\" \"}}]}", "{\"error\":\"upstream error\"}"})
    void fallsBackOnMalformedOrEmptyResponses(String invalid) throws Exception {
        HttpResponse<String> malformed = response(200, invalid);
        HttpResponse<String> success = response(200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
        when(http.<String>send(any(), any())).thenReturn(malformed, success);
        assertEquals("ok", client(cloud("first"), cloud("backup")).generate("s", "u").content());
        verify(http, times(2)).send(any(), any());
    }

    @Test
    void skipsDisabledAndMissingKeyProviders() throws Exception {
        Provider disabled = new Provider("disabled", "https://disabled", "key", "model", 120, 8192, false, true);
        Provider unkeyed = new Provider("unkeyed", "https://unkeyed", " ", "model", 120, 8192, true, true);
        HttpResponse<String> success = response(200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
        when(http.<String>send(any(), any())).thenReturn(success);
        assertEquals("ok", client(disabled, unkeyed, cloud("backup")).generate("s", "u").content());
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertEquals("backup", request.getValue().uri().getHost());
    }

    @Test
    void doesNotResurrectLegacyConfigurationWhenEveryListedProviderIsDisabled() {
        Provider disabled = new Provider("disabled", "https://disabled", "", "model", 120, 8192, false, false);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client(disabled).generate("s", "u"));
        assertTrue(error.getMessage().contains("没有可用的 LLM"));
        verifyNoInteractions(http);
    }

    @Test
    void summarizesAllFailuresWithoutLeakingProviderResponse() throws Exception {
        HttpResponse<String> unauthorized = response(401, "secret-response");
        HttpResponse<String> unavailable = response(503, "secret-response");
        when(http.<String>send(any(), any())).thenReturn(unauthorized, unavailable);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client(cloud("first"), cloud("second")).generate("s", "u"));
        assertTrue(error.getMessage().contains("first: HTTP 401"));
        assertTrue(error.getMessage().contains("second: HTTP 503"));
        assertFalse(error.getMessage().contains("secret-response"));
        assertFalse(error.getMessage().contains("test-key"));
    }

    @Test
    void preservesCancellationInsteadOfCallingBackup() throws Exception {
        when(http.<String>send(any(), any())).thenThrow(new InterruptedException("cancelled"));
        try {
            assertThrows(IllegalStateException.class, () -> client(cloud("first"), cloud("backup")).generate("s", "u"));
            assertTrue(Thread.currentThread().isInterrupted());
            verify(http).send(any(), any());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void supportsLegacySingleModelWithoutProviderList() throws Exception {
        LlmProperties legacy = new LlmProperties("http://localhost:11434/api/generate", "", "qwen2:latest", 120, 8192, null);
        HttpResponse<String> success = response(200, "{\"response\":\"legacy\"}");
        when(http.<String>send(any(), any())).thenReturn(success);
        assertEquals("legacy", new LlmClient(legacy, http).generate("s", "u").content());
    }

    private LlmClient client(Provider... providers) {
        return new LlmClient(new LlmProperties("https://legacy", "", "legacy", 120, 8192, List.of(providers)), http);
    }

    private Provider cloud(String name) {
        return new Provider(name, "https://" + name + "/api/v1", "test-key", "free-model", 120, 8192, true, true);
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<String> response(int status, String body) {
        // Create response mocks before stubbing send(), so Mockito stubbing is never nested.
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return response;
    }

    private JsonNode body(HttpRequest request) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CompletableFuture<Void> complete = new CompletableFuture<>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer buffer) {
                byte[] bytes = new byte[buffer.remaining()];
                buffer.get(bytes);
                output.writeBytes(bytes);
            }
            public void onError(Throwable error) { complete.completeExceptionally(error); }
            public void onComplete() { complete.complete(null); }
        });
        complete.get(5, TimeUnit.SECONDS);
        return new ObjectMapper().readTree(output.toString(StandardCharsets.UTF_8));
    }
}
