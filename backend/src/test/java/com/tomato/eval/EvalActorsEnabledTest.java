package com.tomato.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.integration.IntegrationTest;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Exact {@code POST /api/eval/actors} contract with the flag enabled: field
 * names, counts, capacity, and proof that every returned token actually
 * authenticates as the actor it claims to be.
 */
class EvalActorsEnabledTest extends IntegrationTest {

    @DynamicPropertySource
    static void enableEvalActors(DynamicPropertyRegistry registry) {
        registry.add("tomato.eval.actors-enabled", () -> "true");
    }

    private MvcResult postActors(Object request) throws Exception {
        return mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn();
    }

    private static Map<String, Object> request(int riders, int restaurants, int customers,
                                               int capacity) {
        return Map.of(
                "riders", riders,
                "restaurants", restaurants,
                "customers", customers,
                "near", Map.of("lat", 12.9716, "lng", 77.5946),
                "rider_capacity", capacity);
    }

    @Test
    void responseHonoursTheExactContract() throws Exception {
        JsonNode root = read(postActors(request(3, 2, 4, 2)));

        assertEquals(Set.of("riders", "restaurants", "customers"), fieldNames(root));
        assertEquals(3, root.get("riders").size());
        assertEquals(2, root.get("restaurants").size());
        assertEquals(4, root.get("customers").size());

        Set<String> tokens = new HashSet<>();
        for (JsonNode rider : root.get("riders")) {
            assertEquals(Set.of("id", "token", "capacity"), fieldNames(rider));
            assertEquals(2, rider.get("capacity").asInt());
            tokens.add(rider.get("token").asText());
        }
        for (String array : new String[] {"restaurants", "customers"}) {
            for (JsonNode actor : root.get(array)) {
                assertEquals(Set.of("id", "token"), fieldNames(actor));
                tokens.add(actor.get("token").asText());
            }
        }
        // No token may be shared between actors.
        assertEquals(9, tokens.size());
    }

    @Test
    void returnedTokensAuthenticateAsTheProvisionedActors() throws Exception {
        JsonNode root = read(postActors(request(2, 1, 1, 3)));
        JsonNode rider = root.get("riders").get(0);
        JsonNode restaurant = root.get("restaurants").get(0);
        JsonNode customer = root.get("customers").get(0);

        mockMvc.perform(get("/api/orders")
                        .header("Authorization", bearer(customer.get("token").asText())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        mockMvc.perform(get("/api/riders/{id}/offers", rider.get("id").asText())
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers").isArray());

        mockMvc.perform(get("/api/restaurants")
                        .header("Authorization", bearer(restaurant.get("token").asText())))
                .andExpect(status().isOk());

        // Capacity must be persisted, not just echoed: read it back as admin.
        mockMvc.perform(get("/api/riders/{id}", rider.get("id").asText())
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capacity").value(3));
    }

    @Test
    void rejectsOutOfRangeCountsCoordinatesAndCapacity() throws Exception {
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("riders", -1, "restaurants", 0, "customers", 0,
                                        "near", Map.of("lat", 12.97, "lng", 77.59),
                                        "rider_capacity", 2))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("riders", 0, "restaurants", 0, "customers", 0,
                                        "near", Map.of("lat", 12.97, "lng", 77.59),
                                        "rider_capacity", 0))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("riders", 0, "restaurants", 0, "customers", 0,
                                        "rider_capacity", 2))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void zeroCountsReturnEmptyArrays() throws Exception {
        JsonNode root = read(postActors(request(0, 0, 0, 1)));
        assertEquals(0, root.get("riders").size());
        assertEquals(0, root.get("restaurants").size());
        assertEquals(0, root.get("customers").size());
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new HashSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
