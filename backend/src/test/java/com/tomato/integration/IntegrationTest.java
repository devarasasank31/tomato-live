package com.tomato.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Base class for tests that need real PostgreSQL and Redis. Containers are started once for the
 * whole test JVM (not per test class) so every class shares the same Spring context and ports;
 * Testcontainers' Ryuk reaps them when the JVM exits.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Tag("integration")
public abstract class IntegrationTest {

    protected static final ObjectMapper JSON = new ObjectMapper();

    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("tomato")
            .withUsername("tomato")
            .withPassword("tomato");

    protected static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    protected JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    protected String bearer(String token) {
        return "Bearer " + token;
    }

    protected JsonNode login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email, "password", password))))
                .andReturn();
        if (result.getResponse().getStatus() != 200) {
            throw new IllegalStateException("login failed: " + result.getResponse().getStatus()
                    + " " + result.getResponse().getContentAsString());
        }
        return read(result);
    }

    protected String registerCustomer(String email, String password, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email, "password", password, "displayName", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return read(result).get("accessToken").asText();
    }

    protected HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, bearer(token));
        return headers;
    }

    // ---------------------------------------------------------------- fixtures

    protected static final String ADMIN_EMAIL = "admin@tomato.test";
    protected static final String ADMIN_PASSWORD = "admin-pass-123";
    protected static final String DEFAULT_PASSWORD = "fixture-pass-123";

    @Autowired
    private com.tomato.auth.UserRepository userRepository;

    @Autowired
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private static final java.util.concurrent.atomic.AtomicLong SEQUENCE =
            new java.util.concurrent.atomic.AtomicLong();

    /** Unique identity per call: every test class shares one database. */
    protected String uniqueEmail(String prefix) {
        return prefix + "-" + SEQUENCE.incrementAndGet() + "-"
                + java.util.UUID.randomUUID().toString().substring(0, 8) + "@tomato.test";
    }

    protected String adminToken() throws Exception {
        if (!userRepository.existsByEmail(ADMIN_EMAIL)) {
            userRepository.save(new com.tomato.auth.User(ADMIN_EMAIL,
                    passwordEncoder.encode(ADMIN_PASSWORD),
                    com.tomato.common.security.Role.ADMIN, "Ops Admin"));
        }
        return login(ADMIN_EMAIL, ADMIN_PASSWORD).get("accessToken").asText();
    }

    /** Provisions a restaurant through the admin API; returns {id, token}. */
    protected JsonNode provisionRestaurant(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", uniqueEmail("resto"), "password", DEFAULT_PASSWORD,
                                "displayName", "Owner", "name", name,
                                "address", "12 MG Road", "lat", 12.9716, "lng", 77.5946))))
                .andExpect(status().isOk())
                .andReturn();
        return read(result);
    }

    /** Provisions a rider through the admin API; returns {id, token}. */
    protected JsonNode provisionRider(String name, int capacity) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/admin/riders")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", uniqueEmail("rider"), "password", DEFAULT_PASSWORD,
                                "displayName", name, "name", name, "capacity", capacity))))
                .andExpect(status().isOk())
                .andReturn();
        return read(result);
    }

    protected String addMenuItem(String restaurantToken, String name, long price)
            throws Exception {
        MvcResult result = mockMvc.perform(post("/api/restaurants/menu")
                        .header("Authorization", bearer(restaurantToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("name", name, "price", price))))
                .andExpect(status().isCreated())
                .andReturn();
        return read(result).get("id").asText();
    }

    /** Places an order and returns the created order view. */
    protected JsonNode placeOrder(String customerToken, String restaurantId, String menuItemId,
                                  int quantity) throws Exception {
        return placeOrder(customerToken, restaurantId, menuItemId, quantity, null);
    }

    protected JsonNode placeOrder(String customerToken, String restaurantId, String menuItemId,
                                  int quantity, String idempotencyKey) throws Exception {
        var request = post("/api/orders")
                .header("Authorization", bearer(customerToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "restaurantId", restaurantId,
                        "items", List.of(Map.of("menuItemId", menuItemId, "quantity", quantity)),
                        "destination", Map.of("lat", 12.9352, "lng", 77.6245,
                                "address", "42 Residency Road"))));
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        MvcResult result = mockMvc.perform(request).andExpect(status().isCreated()).andReturn();
        return read(result);
    }

    // ---------------------------------------------------------------- payment webhooks

    @Autowired
    protected com.tomato.payment.WebhookSignature webhookSignature;

    protected String signedWebhookHeader(long epochSeconds, String rawBody) {
        return webhookSignature.sign(epochSeconds, rawBody);
    }

    protected static String webhookBody(String eventId, String type, String orderId, long amount) {
        return "{\"id\":\"" + eventId + "\",\"type\":\"" + type + "\",\"data\":{"
                + "\"order_id\":\"" + orderId + "\",\"amount\":" + amount + "}}";
    }

    protected MvcResult sendWebhook(String rawBody, String signatureHeader) throws Exception {
        var request = post("/api/payments/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .content(rawBody);
        if (signatureHeader != null) {
            request.header("X-Signature", signatureHeader);
        }
        return mockMvc.perform(request).andReturn();
    }

    protected void payOrder(String orderId, long amount, String eventId) throws Exception {
        String body = webhookBody(eventId, "payment.succeeded", orderId, amount);
        MvcResult result = sendWebhook(body,
                signedWebhookHeader(java.time.Instant.now().getEpochSecond(), body));
        if (result.getResponse().getStatus() != 200) {
            throw new IllegalStateException("webhook failed: " + result.getResponse().getStatus()
                    + " " + result.getResponse().getContentAsString());
        }
    }
}
