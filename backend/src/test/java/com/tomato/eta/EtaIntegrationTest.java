package com.tomato.eta;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.dispatch.RiderOffer;
import com.tomato.dispatch.RiderOfferRepository;
import com.tomato.integration.IntegrationTest;
import com.tomato.order.Order;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * ETA columns through the real order lifecycle against PostgreSQL and Redis.
 *
 * <p>Every restaurant in this class sits in its own remote coordinate band
 * (66°N, 25°W), far from the dispatch tests' 64° band and from the Bangalore
 * fixtures, so leftover riders can never receive these orders' offers.
 */
class EtaIntegrationTest extends IntegrationTest {

    private static final AtomicLong COORD_SEQUENCE = new AtomicLong();

    @Autowired private OrderRepository orderRepository;
    @Autowired private RiderOfferRepository offerRepository;
    @Autowired private EtaService etaService;

    private record Scenario(String customerToken, String restaurantId, String restaurantToken,
                            String menuItemId, double restoLat, double restoLng,
                            double destLat, double destLng) {}

    /** Remote coordinates unique to this test: base 66°N, 25°W, 5.5 km apart. */
    private double[] remoteCoords() {
        long n = COORD_SEQUENCE.incrementAndGet();
        return new double[]{66.0 + n * 0.05, -25.0 - n * 0.05};
    }

    private Scenario scenario() throws Exception {
        double[] resto = remoteCoords();
        MvcResult result = mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", uniqueEmail("resto"), "password", DEFAULT_PASSWORD,
                                "displayName", "Owner", "name", "Eta Kitchen",
                                "address", "1 Storgata", "lat", resto[0], "lng", resto[1]))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode restaurant = read(result);
        String menuItemId = addMenuItem(restaurant.get("token").asText(), "Thali", 20000);
        String customerToken = registerCustomer(uniqueEmail("cust"), DEFAULT_PASSWORD, "Nora");
        // Destination 0.03° (~3.3 km) north of the restaurant: a stable leg length
        // that every assertion in this class can reason about.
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

    /** place → pay → accept (payment-gated) → ready, returning the order view. */
    private JsonNode readyOrder(Scenario s) throws Exception {
        JsonNode order = placeOrderAt(s);
        String orderId = order.get("id").asText();
        payOrder(orderId, order.get("total").asLong(), "evt-" + UUID.randomUUID());
        transition(s.restaurantToken(), orderId, "ACCEPTED");
        return transition(s.restaurantToken(), orderId, "READY");
    }

    private JsonNode view(String customerToken, UUID orderId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andReturn();
        return read(result);
    }

    private Order row(UUID orderId) {
        return orderRepository.findById(orderId).orElseThrow();
    }

    private RiderOffer acceptOffer(Scenario s, JsonNode rider, UUID orderId) throws Exception {
        await("pending offer", () -> offerRepository
                .findByOrderIdAndStatus(orderId, RiderOffer.Status.PENDING).isPresent());
        long offerId = offerRepository.findByOrderIdAndStatus(orderId,
                RiderOffer.Status.PENDING).orElseThrow().getId();
        mockMvc.perform(post("/api/dispatch/offers/" + offerId + "/accept")
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isOk());
        return offerRepository.findById(offerId).orElseThrow();
    }

    private static void await(String message, BooleanSupplier condition)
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

    // ---------------------------------------------------------------- tests

    @Test
    void etaIsStoredFromCreationThroughDelivery() throws Exception {
        Scenario s = scenario();
        JsonNode order = placeOrderAt(s);
        UUID id = UUID.fromString(order.get("id").asText());

        // Creation already writes the provisional estimate: ~3.3 km straight line
        // × 1.3 road factor ≈ 4.34 km at 18 km/h ≈ 869 s.
        Order created = row(id);
        org.assertj.core.api.Assertions.assertThat(created.getEtaSeconds())
                .isNotNull().isGreaterThanOrEqualTo(60);
        org.assertj.core.api.Assertions.assertThat(created.getEtaDistanceMeters())
                .isBetween(4_100L, 4_600L);
        org.assertj.core.api.Assertions.assertThat(created.getEtaUpdatedAt()).isNotNull();

        payOrder(id.toString(), order.get("total").asLong(), "evt-" + UUID.randomUUID());
        transition(s.restaurantToken(), id.toString(), "ACCEPTED");
        JsonNode accepted = view(s.customerToken(), id);
        org.assertj.core.api.Assertions
                .assertThat(accepted.get("etaSeconds").asInt()).isGreaterThanOrEqualTo(60);
        org.assertj.core.api.Assertions
                .assertThat(accepted.get("etaDistanceMeters").asLong())
                .isBetween(4_100L, 4_600L);

        // Rider pinned exactly at the restaurant: assignment adds a zero-length
        // pickup leg, so the distance stays in the same band.
        JsonNode rider = riderAt(s.restoLat(), s.restoLng(), 2);
        transition(s.restaurantToken(), id.toString(), "READY");
        acceptOffer(s, rider, id);
        JsonNode assigned = view(s.customerToken(), id);
        org.assertj.core.api.Assertions
                .assertThat(assigned.get("assignedRiderId").asText())
                .isEqualTo(rider.get("id").asText());
        org.assertj.core.api.Assertions
                .assertThat(assigned.get("etaSeconds").asInt()).isGreaterThanOrEqualTo(60);

        transition(rider.get("token").asText(), id.toString(), "PICKED_UP");
        transition(rider.get("token").asText(), id.toString(), "DELIVERED");
        JsonNode delivered = view(s.customerToken(), id);
        org.assertj.core.api.Assertions.assertThat(delivered.get("etaSeconds").asInt()).isZero();
        org.assertj.core.api.Assertions
                .assertThat(row(id).getStatus()).isEqualTo(OrderStatus.DELIVERED);
    }

    @Test
    void assignmentAddsTheRiderToRestaurantLegToTheStoredEta() throws Exception {
        Scenario s = scenario();
        // Rider waits ~890 m from the restaurant, inside the 2500 m dispatch radius.
        JsonNode rider = riderAt(s.restoLat() + 0.008, s.restoLng(), 2);
        JsonNode order = readyOrder(s);
        UUID id = UUID.fromString(order.get("id").asText());

        long beforeAccept = row(id).getEtaDistanceMeters();
        org.assertj.core.api.Assertions.assertThat(beforeAccept).isBetween(4_100L, 4_600L);

        acceptOffer(s, rider, id);

        long afterAccept = row(id).getEtaDistanceMeters();
        // The 890 m rider leg × road factor ≈ 1.16 km must appear in the estimate.
        org.assertj.core.api.Assertions.assertThat(afterAccept - beforeAccept)
                .isGreaterThan(1_000);
        org.assertj.core.api.Assertions.assertThat(afterAccept).isBetween(5_300L, 5_800L);
    }

    @Test
    void stationaryPingsDoNotRewriteTheEtaRow() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.restoLat() + 0.008, s.restoLng(), 2);
        JsonNode order = readyOrder(s);
        UUID id = UUID.fromString(order.get("id").asText());
        acceptOffer(s, rider, id);

        Instant writtenAt = row(id).getEtaUpdatedAt();
        long writtenDistance = row(id).getEtaDistanceMeters();
        Thread.sleep(30);

        // Rider reports the same position: inside the 75 m stale window, so the
        // row must not be touched even though the estimate is recomputed.
        EtaEstimate stationary = etaService.refreshOnPing(id, s.restoLat() + 0.008,
                s.restoLng());
        org.assertj.core.api.Assertions.assertThat(stationary.persisted()).isFalse();
        org.assertj.core.api.Assertions.assertThat(row(id).getEtaUpdatedAt())
                .isEqualTo(writtenAt);
        org.assertj.core.api.Assertions.assertThat(row(id).getEtaDistanceMeters())
                .isEqualTo(writtenDistance);

        Thread.sleep(30);

        // Rider moved ~1.3 km: far outside the window, the row is rewritten.
        EtaEstimate moved = etaService.refreshOnPing(id, s.restoLat() + 0.02, s.restoLng());
        org.assertj.core.api.Assertions.assertThat(moved.persisted()).isTrue();
        org.assertj.core.api.Assertions.assertThat(row(id).getEtaUpdatedAt())
                .isAfter(writtenAt);
        org.assertj.core.api.Assertions.assertThat(row(id).getEtaDistanceMeters())
                .isGreaterThan(writtenDistance);
    }
}
