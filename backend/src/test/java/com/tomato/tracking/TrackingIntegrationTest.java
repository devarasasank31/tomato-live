package com.tomato.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.dispatch.RiderOffer;
import com.tomato.dispatch.RiderOfferRepository;
import com.tomato.integration.IntegrationTest;
import com.tomato.order.Order;
import com.tomato.order.OrderRepository;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Live SSE tracking over a real HTTP connection (RANDOM_PORT), with setup driven
 * through the shared MockMvc against the same context. Each test pins its
 * restaurant to a remote coordinate band (68°N, 30°W) so dispatch leftovers from
 * sibling tests can never attach to these orders.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Tag("integration")
class TrackingIntegrationTest extends IntegrationTest {

    private static final AtomicLong COORD_SEQUENCE = new AtomicLong();

    @LocalServerPort
    private int port;

    @Autowired private OrderRepository orderRepository;
    @Autowired private RiderOfferRepository offerRepository;

    private record Scenario(String customerToken, String restaurantId, String restaurantToken,
                            String menuItemId, double restoLat, double restoLng,
                            double destLat, double destLng) {}

    private double[] remoteCoords() {
        long n = COORD_SEQUENCE.incrementAndGet();
        return new double[]{68.0 + n * 0.05, -30.0 - n * 0.05};
    }

    private Scenario scenario() throws Exception {
        double[] resto = remoteCoords();
        MvcResult result = mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", uniqueEmail("resto"), "password", DEFAULT_PASSWORD,
                                "displayName", "Owner", "name", "Track Kitchen",
                                "address", "1 Storgata", "lat", resto[0], "lng", resto[1]))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode restaurant = read(result);
        String menuItemId = addMenuItem(restaurant.get("token").asText(), "Thali", 20000);
        String customerToken = registerCustomer(uniqueEmail("cust"), DEFAULT_PASSWORD, "Nora");
        return new Scenario(customerToken, restaurant.get("id").asText(),
                restaurant.get("token").asText(), menuItemId,
                resto[0], resto[1], resto[0] + 0.03, resto[1]);
    }

    private JsonNode riderAt(double lat, double lng, int capacity) throws Exception {
        JsonNode rider = provisionRider("Rider", capacity);
        mockMvc.perform(post("/api/riders/" + rider.get("id").asText() + "/location")
                        .header("Authorization", bearer(rider.get("token").asText()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("lat", lat, "lng", lng))))
                .andExpect(status().isOk());
        return rider;
    }

    private JsonNode placeOrderAt(Scenario s) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/orders")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "restaurantId", s.restaurantId(),
                                "items", List.of(Map.of("menuItemId", s.menuItemId(),
                                        "quantity", 1)),
                                "destination", Map.of("lat", s.destLat(), "lng", s.destLng(),
                                        "address", "7 North Road")))))
                .andExpect(status().isCreated())
                .andReturn();
        return read(result);
    }

    private JsonNode transition(String token, String orderId, String status) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"" + status + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return read(result);
    }

    private void acceptOffer(Scenario s, JsonNode rider, UUID orderId) throws Exception {
        awaitState("pending offer", () -> offerRepository
                .findByOrderIdAndStatus(orderId, RiderOffer.Status.PENDING).isPresent());
        long offerId = offerRepository.findByOrderIdAndStatus(orderId,
                RiderOffer.Status.PENDING).orElseThrow().getId();
        mockMvc.perform(post("/api/dispatch/offers/" + offerId + "/accept")
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isOk());
    }

    private static void awaitState(String message, java.util.function.BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        org.junit.jupiter.api.Assertions.fail(message);
    }

    // ---------------------------------------------------------------- SSE client

    private SseStream subscribe(String token, UUID orderId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId
                        + "/track"))
                .header("Authorization", bearer(token))
                .header("Accept", "text/event-stream")
                .GET().build();
        HttpResponse<InputStream> response = http().send(request,
                HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode())
                .as("SSE subscription status for order " + orderId)
                .isEqualTo(200);
        return new SseStream(response.body());
    }

    private static HttpClient http() {
        return HttpClient.newHttpClient();
    }

    private record SseMessage(String event, String data) {}

    /** Minimal SSE reader: parses event/data lines into a queue, ignores heartbeats. */
    private static final class SseStream implements AutoCloseable {
        private final InputStream body;
        private final BlockingQueue<SseMessage> messages = new LinkedBlockingQueue<>();
        private final List<SseMessage> received = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final Thread reader;

        SseStream(InputStream body) {
            this.body = body;
            this.reader = new Thread(this::readLoop, "sse-reader");
            this.reader.setDaemon(true);
            this.reader.start();
        }

        private void readLoop() {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(body, StandardCharsets.UTF_8))) {
                String line;
                String event = "message";
                String data = null;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (data != null) {
                            SseMessage message = new SseMessage(event, data);
                            received.add(message);
                            messages.add(message);
                        }
                        event = "message";
                        data = null;
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue; // heartbeat comment
                    }
                    if (line.startsWith("event:")) {
                        event = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        String chunk = line.substring(5);
                        if (chunk.startsWith(" ")) {
                            chunk = chunk.substring(1);
                        }
                        data = data == null ? chunk : data + "\n" + chunk;
                    }
                }
            } catch (IOException closed) {
                // Stream closed by the test or the server; nothing to do.
            }
        }

        /** Waits for the next event of the given name whose payload satisfies the check. */
        JsonNode await(String eventName, Predicate<JsonNode> payloadCheck)
                throws InterruptedException {
            long deadline = System.currentTimeMillis() + 15_000;
            while (true) {
                long remaining = deadline - System.currentTimeMillis();
                SseMessage message = remaining > 0
                        ? messages.poll(remaining, TimeUnit.MILLISECONDS) : null;
                if (message == null) {
                    org.junit.jupiter.api.Assertions.fail("timed out waiting for event '"
                            + eventName + "'; received so far: " + received);
                }
                if (!message.event().equals(eventName)) {
                    continue;
                }
                try {
                    JsonNode payload = JSON.readTree(message.data());
                    if (payloadCheck.test(payload)) {
                        return payload;
                    }
                    org.junit.jupiter.api.Assertions.fail("event '" + eventName
                            + "' failed payload check: " + message.data());
                } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                    org.junit.jupiter.api.Assertions.fail("event '" + eventName
                            + "' carried unparseable data: " + message.data());
                }
            }
        }

        @Override
        public void close() throws Exception {
            body.close();
            reader.join(2_000);
        }
    }

    // ---------------------------------------------------------------- tests

    @Test
    void subscriberReceivesSnapshotAndEveryLifecycleEvent() throws Exception {
        Scenario s = scenario();
        JsonNode order = placeOrderAt(s);
        UUID id = UUID.fromString(order.get("id").asText());

        try (SseStream stream = subscribe(s.customerToken(), id)) {
            JsonNode snapshot = stream.await("snapshot",
                    payload -> id.toString().equals(payload.get("id").asText()));
            assertThat(snapshot.get("status").asText()).isEqualTo("PLACED");
            assertThat(snapshot.get("etaSeconds").asInt()).isGreaterThanOrEqualTo(60);

            payOrder(id.toString(), order.get("total").asLong(), "evt-" + UUID.randomUUID());
            transition(s.restaurantToken(), id.toString(), "ACCEPTED");
            JsonNode accepted = stream.await("status", payload -> "ACCEPTED"
                    .equals(payload.get("status").asText()));
            assertThat(accepted.get("etaSeconds").asInt()).isGreaterThanOrEqualTo(60);
            assertThat(accepted.get("etaDistanceMeters").asLong()).isPositive();

            JsonNode rider = riderAt(s.restoLat(), s.restoLng(), 2);
            transition(s.restaurantToken(), id.toString(), "READY");
            JsonNode ready = stream.await("status",
                    payload -> "READY".equals(payload.get("status").asText()));
            assertThat(ready.get("assignedRiderId").isNull()).isTrue();

            acceptOffer(s, rider, id);
            JsonNode assigned = stream.await("assigned", payload -> rider.get("id").asText()
                    .equals(payload.get("riderId").asText()));
            assertThat(assigned.get("etaSeconds").asInt()).isGreaterThanOrEqualTo(60);

            transition(rider.get("token").asText(), id.toString(), "PICKED_UP");
            stream.await("status",
                    payload -> "PICKED_UP".equals(payload.get("status").asText()));

            transition(rider.get("token").asText(), id.toString(), "DELIVERED");
            JsonNode delivered = stream.await("status",
                    payload -> "DELIVERED".equals(payload.get("status").asText()));
            assertThat(delivered.get("etaSeconds").asInt()).isZero();
        }
    }

    @Test
    void riderMovementStreamsPositionAndRefreshesStoredEta() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.restoLat() + 0.008, s.restoLng(), 2);
        JsonNode order = placeOrderAt(s);
        UUID id = UUID.fromString(order.get("id").asText());
        payOrder(id.toString(), order.get("total").asLong(), "evt-" + UUID.randomUUID());
        transition(s.restaurantToken(), id.toString(), "ACCEPTED");
        transition(s.restaurantToken(), id.toString(), "READY");
        acceptOffer(s, rider, id);

        long beforePing = orderRepository.findById(id).orElseThrow().getEtaDistanceMeters();

        try (SseStream stream = subscribe(s.customerToken(), id)) {
            stream.await("snapshot", payload -> id.toString().equals(payload.get("id").asText()));

            // Rider reports a position 1.3 km away: far outside the stale window.
            double movedLat = s.restoLat() + 0.02;
            mockMvc.perform(post("/api/riders/" + rider.get("id").asText() + "/location")
                            .header("Authorization", bearer(rider.get("token").asText()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    Map.of("lat", movedLat, "lng", s.restoLng()))))
                    .andExpect(status().isOk());

            JsonNode position = stream.await("rider", payload -> id.toString()
                    .equals(payload.get("orderId").asText()));
            assertThat(position.get("lat").asDouble())
                    .isCloseTo(movedLat, org.assertj.core.data.Offset.offset(1e-6));
            assertThat(position.get("etaSeconds").asInt()).isPositive();
            assertThat(position.get("phase").asText()).isEqualTo("TO_PICKUP");
        }

        // The listener writes the row before emitting the frame, so the stored
        // distance must already reflect the new position.
        Order refreshed = orderRepository.findById(id).orElseThrow();
        assertThat(refreshed.getEtaDistanceMeters()).isGreaterThan(beforePing);
    }

    @Test
    void trackingIsScopedToOrderParticipants() throws Exception {
        Scenario s = scenario();
        JsonNode order = placeOrderAt(s);
        UUID id = UUID.fromString(order.get("id").asText());
        String url = "http://localhost:" + port + "/api/orders/" + id + "/track";

        // Anonymous callers never reach the stream.
        HttpResponse<InputStream> anonymous = http().send(HttpRequest.newBuilder()
                .uri(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(anonymous.statusCode()).isEqualTo(401);
        anonymous.body().close();

        // Another customer is rejected by the same visibility rules as GET.
        String strangerToken = registerCustomer(uniqueEmail("cust"), DEFAULT_PASSWORD, "Mira");
        HttpResponse<InputStream> stranger = http().send(HttpRequest.newBuilder()
                .uri(URI.create(url)).header("Authorization", bearer(strangerToken)).GET()
                .build(), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(stranger.statusCode()).isEqualTo(403);
        stranger.body().close();

        // The owner and an admin both receive a snapshot.
        try (SseStream owner = subscribe(s.customerToken(), id)) {
            owner.await("snapshot",
                    payload -> id.toString().equals(payload.get("id").asText()));
        }
        try (SseStream admin = subscribe(adminToken(), id)) {
            admin.await("snapshot",
                    payload -> id.toString().equals(payload.get("id").asText()));
        }
    }

    @Test
    void cancellationCarriesANullEtaInsteadOfCrashingTheStream() throws Exception {
        Scenario s = scenario();
        JsonNode order = placeOrderAt(s);
        UUID id = UUID.fromString(order.get("id").asText());

        try (SseStream stream = subscribe(s.customerToken(), id)) {
            stream.await("snapshot", payload -> id.toString().equals(payload.get("id").asText()));

            transition(s.customerToken(), id.toString(), "CANCELLED");
            JsonNode cancelled = stream.await("status",
                    payload -> "CANCELLED".equals(payload.get("status").asText()));
            assertThat(cancelled.get("etaSeconds").isNull()).isTrue();
            assertThat(cancelled.get("etaDistanceMeters").asLong()).isPositive();
        }
    }
}
