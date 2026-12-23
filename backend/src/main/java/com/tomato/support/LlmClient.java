package com.tomato.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Thin client for an OpenAI-compatible chat-completions endpoint. Every failure
 * mode maps to an explicit API error (503 unreachable/timeout, 502 bad payload
 * or status) — the support layer never fabricates an answer when the provider
 * misbehaves.
 */
@Component
public class LlmClient {

    /** One function call requested by the model. */
    public record ToolCall(String id, String name, String arguments) {}

    /** Model turn: free text, zero or more tool calls (never both meaningfully). */
    public record Reply(String content, List<ToolCall> toolCalls) {}

    private final AppProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public LlmClient(AppProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public boolean isConfigured() {
        AppProperties.Llm llm = properties.llm();
        return notBlank(llm.providerUrl()) && notBlank(llm.apiKey()) && notBlank(llm.model());
    }

    public String model() {
        return properties.llm().model();
    }

    /**
     * Sends the conversation and returns the model's turn.
     *
     * @param messages OpenAI-style message list (system/user/assistant/tool)
     * @param tools    function schemas the model may call
     */
    public Reply chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        AppProperties.Llm llm = properties.llm();
        ObjectNode body = mapper.createObjectNode();
        body.put("model", llm.model());
        body.put("temperature", 0.2);
        body.set("messages", mapper.valueToTree(messages));
        body.set("tools", mapper.valueToTree(tools));

        String endpoint = llm.providerUrl().replaceAll("/+$", "") + "/chat/completions";
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(llm.timeoutSeconds()))
                .header("Authorization", "Bearer " + llm.apiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        body.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException ex) {
            throw ApiException.serviceUnavailable("AI provider timed out after "
                    + llm.timeoutSeconds() + "s");
        } catch (IOException ex) {
            throw ApiException.serviceUnavailable("AI provider is unreachable: "
                    + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw ApiException.serviceUnavailable("Interrupted while calling the AI provider");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw ApiException.badGateway(
                    "AI provider returned HTTP " + response.statusCode());
        }

        JsonNode root;
        try {
            root = mapper.readTree(response.body());
        } catch (IOException ex) {
            throw ApiException.badGateway("AI provider returned a malformed JSON response");
        }
        JsonNode message = root.path("choices").path(0).path("message");
        if (message.isMissingNode()) {
            throw ApiException.badGateway("AI provider response contained no choices");
        }
        String content = message.path("content").isNull() || message.path("content").isMissingNode()
                ? null
                : message.path("content").asText();
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode node : message.path("tool_calls")) {
            calls.add(new ToolCall(
                    node.path("id").asText(),
                    node.path("function").path("name").asText(),
                    node.path("function").path("arguments").asText("{}")));
        }
        return new Reply(content, calls);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
