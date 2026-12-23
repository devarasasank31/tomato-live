package com.tomato.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.integration.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class OrderLifecycleIntegrationTest extends IntegrationTest {

    private static final long MENU_PRICE = 25000;
    private static final long DELIVERY_FEE = 3000;

    private record Scenario(String customerToken, String restaurantId, String restaurantToken,
                            String menuItemId, String riderToken, String riderId) {}

    private Scenario scenario() throws Exception {
        JsonNode restaurant = provisionRestaurant("Biryani Blues");
        String menuItemId = addMenuItem(restaurant.get("token").asText(), "Chicken Biryani",
                MENU_PRICE);
        String customerToken = registerCustomer(uniqueEmail("cust"), DEFAULT_PASSWORD, "Asha");
        JsonNode rider = provisionRider("Ravi", 2);
        return new Scenario(customerToken, restaurant.get("id").asText(),
                restaurant.get("token").asText(), menuItemId, rider.get("token").asText(),
                rider.get("id").asText());
    }

    /** Applies a status transition and returns the resulting order view. */
    private JsonNode transition(String token, String orderId, String status) throws Exception {
        var result = mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"" + status + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return read(result);
    }

    // ---------------------------------------------------------------- creation & pricing

    @Test
    void computesTotalsServerSideFromMenuPrices() throws Exception {
        Scenario s = scenario();

        JsonNode order = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 2);

        long expectedSubtotal = MENU_PRICE * 2;
        org.assertj.core.api.Assertions.assertThat(order.get("status").asText()).isEqualTo("PLACED");
        org.assertj.core.api.Assertions.assertThat(order.get("subtotal").asLong())
                .isEqualTo(expectedSubtotal);
        org.assertj.core.api.Assertions.assertThat(order.get("deliveryFee").asLong())
                .isEqualTo(DELIVERY_FEE);
        org.assertj.core.api.Assertions.assertThat(order.get("total").asLong())
                .isEqualTo(expectedSubtotal + DELIVERY_FEE);
        org.assertj.core.api.Assertions.assertThat(order.get("paymentStatus").asText())
                .isEqualTo("PENDING");
        org.assertj.core.api.Assertions.assertThat(order.get("items").size()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(order.get("items").get(0).get("name").asText())
                .isEqualTo("Chicken Biryani");
    }

    @Test
    void rejectsMenuItemFromAnotherRestaurant() throws Exception {
        Scenario s = scenario();
        JsonNode otherRestaurant = provisionRestaurant("Other Cafe");
        String otherItem = addMenuItem(otherRestaurant.get("token").asText(), "Dosa", 12000);

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "restaurantId", s.restaurantId(),
                                "items", List.of(Map.of("menuItemId", otherItem, "quantity", 1)),
                                "destination", Map.of("lat", 12.9, "lng", 77.6,
                                        "address", "Somewhere")))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsOutOfRangeDestinationAndEmptyItems() throws Exception {
        Scenario s = scenario();

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "restaurantId", s.restaurantId(),
                                "items", List.of(Map.of("menuItemId", s.menuItemId(), "quantity", 1)),
                                "destination", Map.of("lat", 91.0, "lng", 77.6,
                                        "address", "Nowhere")))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "restaurantId", s.restaurantId(),
                                "items", List.of(),
                                "destination", Map.of("lat", 12.9, "lng", 77.6,
                                        "address", "Somewhere")))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlyCustomersCanPlaceOrders() throws Exception {
        Scenario s = scenario();

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", bearer(s.restaurantToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "restaurantId", s.restaurantId(),
                                "items", List.of(Map.of("menuItemId", s.menuItemId(), "quantity", 1)),
                                "destination", Map.of("lat", 12.9, "lng", 77.6,
                                        "address", "Somewhere")))))
                .andExpect(status().isForbidden());
    }

    // ---------------------------------------------------------------- idempotency

    @Test
    void sameIdempotencyKeyReturnsTheSameOrder() throws Exception {
        Scenario s = scenario();
        String key = "idem-" + UUID.randomUUID();

        JsonNode first = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1, key);
        JsonNode second = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1, key);

        org.assertj.core.api.Assertions.assertThat(second.get("id").asText())
                .isEqualTo(first.get("id").asText());

        mockMvc.perform(get("/api/orders").header("Authorization", bearer(s.customerToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void idempotencyKeyRejectedWhenPayloadDiffers() throws Exception {
        Scenario s = scenario();
        String key = "idem-" + UUID.randomUUID();

        placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1, key);

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", bearer(s.customerToken()))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "restaurantId", s.restaurantId(),
                                "items", List.of(Map.of("menuItemId", s.menuItemId(), "quantity", 2)),
                                "destination", Map.of("lat", 12.9, "lng", 77.6,
                                        "address", "Different address")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("different request payload")));
    }

    @Test
    void withoutKeyEachRequestCreatesANewOrder() throws Exception {
        Scenario s = scenario();

        JsonNode first = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1);
        JsonNode second = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1);

        org.assertj.core.api.Assertions.assertThat(second.get("id").asText())
                .isNotEqualTo(first.get("id").asText());
    }

    // ---------------------------------------------------------------- state machine

    @Test
    void acceptanceRequiresConfirmedPayment() throws Exception {
        Scenario s = scenario();
        JsonNode order = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1);

        mockMvc.perform(post("/api/orders/" + order.get("id").asText() + "/status")
                        .header("Authorization", bearer(s.restaurantToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("Payment must be confirmed")));

        // Paying does not auto-accept: status must still be PLACED.
        payOrder(order.get("id").asText(), order.get("total").asLong(), "evt-pay-1");
        mockMvc.perform(get("/api/orders/" + order.get("id").asText())
                        .header("Authorization", bearer(s.customerToken())))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"));
    }

    @Test
    void walksTheFullLifecycleToReady() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1)
                .get("id").asText();
        payOrder(orderId, MENU_PRICE + DELIVERY_FEE, "evt-pay-2");

        transition(s.restaurantToken(), orderId, "ACCEPTED");
        transition(s.restaurantToken(), orderId, "READY");

        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", bearer(s.customerToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.events[?(@.type == 'PLACED')]").exists())
                .andExpect(jsonPath("$.events[?(@.type == 'PAYMENT_SUCCEEDED')]").exists())
                .andExpect(jsonPath("$.events[?(@.type == 'ACCEPTED')]").exists())
                .andExpect(jsonPath("$.events[?(@.type == 'READY')]").exists());
    }

    @Test
    void rejectsIllegalTransitionsWithConflict() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1)
                .get("id").asText();
        payOrder(orderId, MENU_PRICE + DELIVERY_FEE, "evt-pay-3");

        // Skipping ACCEPTED is illegal.
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(s.restaurantToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isConflict());

        transition(s.restaurantToken(), orderId, "ACCEPTED");

        // Going backwards is illegal; the admin role passes authorization, so the state machine
        // itself rejects the transition with 409.
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PLACED\"}"))
                .andExpect(status().isConflict());

        // Unknown status strings are rejected outright.
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(s.restaurantToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"TELEPORTED\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void enforcesRoleAndOwnershipOnTransitions() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1)
                .get("id").asText();
        payOrder(orderId, MENU_PRICE + DELIVERY_FEE, "evt-pay-4");

        // Customers cannot accept orders.
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isForbidden());

        // Another restaurant cannot manage this order.
        JsonNode otherRestaurant = provisionRestaurant("Competitor Cafe");
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(otherRestaurant.get("token").asText()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isForbidden());

        // A rider with no assignment cannot pick up.
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(s.riderToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isForbidden());

        // Restaurants cannot mark pickup or delivery.
        transition(s.restaurantToken(), orderId, "ACCEPTED");
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(s.restaurantToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void pickupAndDeliveryRequireAnAssignedRider() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1)
                .get("id").asText();
        payOrder(orderId, MENU_PRICE + DELIVERY_FEE, "evt-pay-5");
        transition(s.restaurantToken(), orderId, "ACCEPTED");
        transition(s.restaurantToken(), orderId, "READY");

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PICKED_UP\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("no assigned rider")));
    }

    @Test
    void cancellationRulesAreExplicit() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1)
                .get("id").asText();

        // Customer can cancel while PLACED.
        transition(s.customerToken(), orderId, "CANCELLED");
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", bearer(s.customerToken())))
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // Terminal orders cannot move again.
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void customerCannotCancelAfterAcceptance() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1)
                .get("id").asText();
        payOrder(orderId, MENU_PRICE + DELIVERY_FEE, "evt-pay-6");
        transition(s.restaurantToken(), orderId, "ACCEPTED");

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(s.customerToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELLED\"}"))
                .andExpect(status().isConflict());

        // The restaurant may still cancel before pickup.
        transition(s.restaurantToken(), orderId, "CANCELLED");
    }

    // ---------------------------------------------------------------- visibility

    @Test
    void customersCannotReadOtherCustomersOrders() throws Exception {
        Scenario s = scenario();
        String orderId = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1)
                .get("id").asText();
        String intruder = registerCustomer(uniqueEmail("intruder"), DEFAULT_PASSWORD, "Mallory");

        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", bearer(intruder)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/orders/" + orderId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", bearer(s.restaurantToken())))
                .andExpect(status().isOk());
    }

    @Test
    void listIsScopedToTheCallersRole() throws Exception {
        Scenario s = scenario();
        placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1);

        mockMvc.perform(get("/api/orders").header("Authorization", bearer(s.customerToken())))
                .andExpect(jsonPath("$.length()").value(1));

        mockMvc.perform(get("/api/orders").header("Authorization", bearer(s.restaurantToken())))
                .andExpect(jsonPath("$.length()").value(1));

        String otherToken = registerCustomer(uniqueEmail("other"), DEFAULT_PASSWORD, "Other");
        mockMvc.perform(get("/api/orders").header("Authorization", bearer(otherToken)))
                .andExpect(jsonPath("$.length()").value(0));
    }
}
