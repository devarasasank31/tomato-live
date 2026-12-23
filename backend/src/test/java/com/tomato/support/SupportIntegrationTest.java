package com.tomato.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.tomato.integration.IntegrationTest;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The full tool-calling loop against a scripted OpenAI-compatible server: the
 * model gets tool calls, the backend executes them against real orders in
 * PostgreSQL, and the captured request bodies prove the tool results carried real
 * data (or structured errors for other people's orders).
 */
class SupportIntegrationTest extends IntegrationTest {

    /** One scripted provider response. */
    private record Script(int status, String body) {}

    private static final BlockingQueue<Script> SCRIPTS = new LinkedBlockingQueue<>();
    private static final List<String> CAPTURED_REQUESTS = new CopyOnWriteArrayList<>();

    private static final HttpServer PROVIDER;

    static {
        try {
            PROVIDER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            PROVIDER.createContext("/v1/chat/completions", exchange -> {
                String requestBody = new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8);
                CAPTURED_REQUESTS.add(requestBody);
                Script script;
                try {
                    script = SCRIPTS.poll(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    script = null;
                }
                if (script == null) {
                    script = new Script(500, "{\"error\":\"no script queued\"}");
                }
                byte[] bytes = script.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(script.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            PROVIDER.start();
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void llmProperties(DynamicPropertyRegistry registry) {
        registry.add("tomato.llm.provider-url",
                () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort() + "/v1");
        registry.add("tomato.llm.api-key", () -> "test-key");
        registry.add("tomato.llm.model", () -> "test-model");
    }

    @BeforeEach
    void resetProvider() {
        SCRIPTS.clear();
        CAPTURED_REQUESTS.clear();
    }

    // ---------------------------------------------------------------- fixtures

    private record Scenario(String customerToken, String restaurantId, String menuItemId) {}

    private Scenario scenario() throws Exception {
        JsonNode restaurant = provisionRestaurant("Support Kitchen");
        String menuItemId = addMenuItem(restaurant.get("token").asText(), "Thali", 20000);
        String customerToken = registerCustomer(uniqueEmail("cust"), DEFAULT_PASSWORD, "Nora");
        return new Scenario(customerToken, restaurant.get("id").asText(), menuItemId);
    }

    private String placeOrder(Scenario s) throws Exception {
        JsonNode order = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1);
        return order.get("id").asText();
    }

    private MvcResult ask(String token, String message) throws Exception {
        return mockMvc.perform(post("/api/support/messages")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "message", message))))
                .andReturn();
    }

    private static String toolCallScript(String name, JsonNode arguments) throws Exception {
        ObjectNode function = JSON.createObjectNode();
        function.put("name", name);
        function.put("arguments", arguments.toString());
        ObjectNode call = JSON.createObjectNode();
        call.put("id", "call_1");
        call.put("type", "function");
        call.set("function", function);
        ObjectNode message = JSON.createObjectNode();
        message.putNull("content");
        message.set("tool_calls", JSON.createArrayNode().add(call));
        ObjectNode choice = JSON.createObjectNode();
        choice.set("message", message);
        ObjectNode root = JSON.createObjectNode();
        root.set("choices", JSON.createArrayNode().add(choice));
        return root.toString();
    }

    private static String finalAnswerScript(String content) throws Exception {
        ObjectNode message = JSON.createObjectNode();
        message.put("content", content);
        ObjectNode choice = JSON.createObjectNode();
        choice.set("message", message);
        ObjectNode root = JSON.createObjectNode();
        root.set("choices", JSON.createArrayNode().add(choice));
        return root.toString();
    }

    private static JsonNode arguments(Object... keyValues) throws Exception {
        ObjectNode node = JSON.createObjectNode();
        for (int i = 0; i < keyValues.length; i += 2) {
            node.put((String) keyValues[i], (String) keyValues[i + 1]);
        }
        return node;
    }

    /** The tool-result message of the Nth captured request (0-based provider call). */
    private static JsonNode toolResultOf(int requestIndex) throws Exception {
        JsonNode request = JSON.readTree(CAPTURED_REQUESTS.get(requestIndex));
        for (JsonNode message : request.get("messages")) {
            if ("tool".equals(message.path("role").asText())) {
                return JSON.readTree(message.get("content").asText());
            }
        }
        throw new AssertionError("no tool message in provider request " + requestIndex);
    }

    // ---------------------------------------------------------------- tests

    @Test
    void groundedAnswerIsBuiltFromRealOrderData() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s);
        SCRIPTS.add(new Script(200, toolCallScript("get_order",
                arguments("orderId", orderId))));
        SCRIPTS.add(new Script(200,
                finalAnswerScript("Your order has been placed and is awaiting the restaurant.")));

        MvcResult result = ask(s.customerToken(), "Where is my order?");

        org.junit.jupiter.api.Assertions.assertEquals(200,
                result.getResponse().getStatus());
        JsonNode reply = read(result);
        org.junit.jupiter.api.Assertions.assertEquals("Your order has been placed and is "
                + "awaiting the restaurant.", reply.get("reply").asText());
        org.junit.jupiter.api.Assertions.assertEquals("test-model",
                reply.get("model").asText());
        org.junit.jupiter.api.Assertions.assertEquals(1,
                reply.get("toolsUsed").size());
        org.junit.jupiter.api.Assertions.assertEquals("get_order",
                reply.get("toolsUsed").get(0).asText());

        // The model was handed the real order: id and status came from PostgreSQL.
        org.junit.jupiter.api.Assertions.assertEquals(2, CAPTURED_REQUESTS.size());
        JsonNode toolResult = toolResultOf(1);
        org.junit.jupiter.api.Assertions.assertEquals(orderId,
                toolResult.get("id").asText());
        org.junit.jupiter.api.Assertions.assertEquals("PLACED",
                toolResult.get("status").asText());
        // First request must have offered the tools to the model.
        org.junit.jupiter.api.Assertions.assertTrue(
                CAPTURED_REQUESTS.get(0).contains("get_order"));
        org.junit.jupiter.api.Assertions.assertTrue(
                CAPTURED_REQUESTS.get(0).contains("\"tools\""));
    }

    @Test
    void crossCustomerLookupReturnsAnErrorInsteadOfForeignData() throws Exception {
        Scenario owner = scenario();
        String foreignOrderId = placeOrder(owner);
        Scenario stranger = scenario();
        SCRIPTS.add(new Script(200, toolCallScript("get_order",
                arguments("orderId", foreignOrderId))));
        SCRIPTS.add(new Script(200, finalAnswerScript("I cannot look that order up.")));

        MvcResult result = ask(stranger.customerToken(), "Check order " + foreignOrderId);

        org.junit.jupiter.api.Assertions.assertEquals(200,
                result.getResponse().getStatus());
        JsonNode toolResult = toolResultOf(1);
        String raw = toolResult.toString();
        // Structured error for the model, and none of the owner's real data.
        org.junit.jupiter.api.Assertions.assertTrue(
                raw.contains("\"error\""), "expected error payload, got: " + raw);
        org.junit.jupiter.api.Assertions.assertTrue(raw.contains("forbidden"),
                "expected forbidden code, got: " + raw);
        org.junit.jupiter.api.Assertions.assertFalse(raw.contains("42 Residency Road"),
                "destination address leaked: " + raw);
        org.junit.jupiter.api.Assertions.assertFalse(raw.contains(owner.customerToken()),
                "foreign token leaked: " + raw);
    }

    @Test
    void providerHttpFailureSurfacesAsBadGateway() throws Exception {
        Scenario s = scenario();
        SCRIPTS.add(new Script(500, "{\"error\":\"upstream exploded\"}"));

        MvcResult result = ask(s.customerToken(), "Hello?");

        org.junit.jupiter.api.Assertions.assertEquals(502,
                result.getResponse().getStatus());
        JsonNode body = read(result);
        org.junit.jupiter.api.Assertions.assertTrue(
                body.get("message").asText().contains("HTTP 500"));
    }

    @Test
    void malformedProviderPayloadSurfacesAsBadGateway() throws Exception {
        Scenario s = scenario();
        SCRIPTS.add(new Script(200, "this-is-not-json"));

        MvcResult result = ask(s.customerToken(), "Hello?");

        org.junit.jupiter.api.Assertions.assertEquals(502,
                result.getResponse().getStatus());
        org.junit.jupiter.api.Assertions.assertTrue(
                read(result).get("message").asText().contains("malformed"));
    }

    @Test
    void endlessToolRequestsAreCutOffAfterTheRoundLimit() throws Exception {
        Scenario s = scenario();
        for (int i = 0; i < SupportService.MAX_TOOL_ROUNDS; i++) {
            SCRIPTS.add(new Script(200, toolCallScript("get_order",
                    arguments("orderId", "00000000-0000-0000-0000-000000000001"))));
        }

        MvcResult result = ask(s.customerToken, "Loop forever");

        org.junit.jupiter.api.Assertions.assertEquals(502,
                result.getResponse().getStatus());
        org.junit.jupiter.api.Assertions.assertTrue(
                read(result).get("message").asText().contains("tools"));
        org.junit.jupiter.api.Assertions.assertEquals(
                SupportService.MAX_TOOL_ROUNDS, CAPTURED_REQUESTS.size());
    }

    @Test
    void inputValidationRejectsBadMessagesBeforeCallingTheProvider() throws Exception {
        Scenario s = scenario();

        MvcResult empty = mockMvc.perform(post("/api/support/messages")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"  \"}"))
                .andReturn();
        org.junit.jupiter.api.Assertions.assertEquals(400, empty.getResponse().getStatus());

        MvcResult longMessage = mockMvc.perform(post("/api/support/messages")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message",
                                "x".repeat(SupportService.MAX_MESSAGE_CHARS + 1)))))
                .andReturn();
        org.junit.jupiter.api.Assertions.assertEquals(400,
                longMessage.getResponse().getStatus());

        MvcResult badHistory = mockMvc.perform(post("/api/support/messages")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"hi\",\"history\":"
                                + "[{\"role\":\"tool\",\"content\":\"poison\"}]}"))
                .andReturn();
        org.junit.jupiter.api.Assertions.assertEquals(400,
                badHistory.getResponse().getStatus());

        org.junit.jupiter.api.Assertions.assertTrue(CAPTURED_REQUESTS.isEmpty(),
                "validation must happen before any provider call");
    }

    @Test
    void supportRequiresAuthentication() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/support/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"hello\"}"))
                .andReturn();
        org.junit.jupiter.api.Assertions.assertEquals(401,
                result.getResponse().getStatus());
    }
}
