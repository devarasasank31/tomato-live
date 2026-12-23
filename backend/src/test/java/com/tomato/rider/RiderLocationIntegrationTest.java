package com.tomato.rider;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.integration.IntegrationTest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Rider location ingestion, Redis GEO search, and offline detection against real Redis and
 * PostgreSQL containers.
 */
class RiderLocationIntegrationTest extends IntegrationTest {

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private org.springframework.data.redis.core.StringRedisTemplate redis;

    @Autowired
    private com.tomato.config.AppProperties properties;

    @Autowired
    private RiderOfflineSweeper sweeper;

    // ---------------------------------------------------------------- helpers

    private record RiderFixture(JsonNode rider) {
        String id() {
            return rider.get("id").asText();
        }

        String token() {
            return rider.get("token").asText();
        }
    }

    private RiderFixture provisionOnlineRider() throws Exception {
        return new RiderFixture(provisionRider("Rider", 3));
    }

    private MvcResult ping(String riderId, String token, double lat, double lng)
            throws Exception {
        return mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("lat", lat, "lng", lng))))
                .andReturn();
    }

    private void pingOk(String riderId, String token, double lat, double lng) throws Exception {
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("lat", lat, "lng", lng))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.online").value(true));
    }

    // ---------------------------------------------------------------- ingestion

    @Test
    void riderPublishesLocationAndPersistsIt() throws Exception {
        RiderFixture rider = provisionOnlineRider();

        MvcResult result = ping(rider.id(), rider.token(), 12.9716, 77.5946);
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", bearer(rider.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lat").value(12.9716))
                .andExpect(jsonPath("$.lng").value(77.5946))
                .andExpect(jsonPath("$.online").value(true));

        // The database row was written on the first ping (nothing persisted yet).
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/riders/" + rider.id())
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastLat").value(12.9716));
        org.junit.jupiter.api.Assertions.assertTrue(read(result).get("persistedToDatabase").asBoolean(),
                "first ping must persist to PostgreSQL");
    }

    @Test
    void secondPingWithinThrottleSkipsDatabaseWrite() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        pingOk(rider.id(), rider.token(), 12.97, 77.59);

        MvcResult second = ping(rider.id(), rider.token(), 12.98, 77.60);
        org.junit.jupiter.api.Assertions.assertFalse(
                read(second).get("persistedToDatabase").asBoolean(),
                "second ping inside the 15 s throttle must not write PostgreSQL");

        // Redis still has the newest position.
        mockMvc.perform(get("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.online").value(true));
    }

    @Test
    void riderCannotPublishSomeoneElsesLocation() throws Exception {
        RiderFixture target = provisionOnlineRider();
        RiderFixture other = provisionOnlineRider();

        mockMvc.perform(post("/api/riders/" + target.id() + "/location")
                        .header("Authorization", bearer(other.token()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9,\"lng\":77.6}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminMayPublishOnBehalfOfARider() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.97,\"lng\":77.59}"))
                .andExpect(status().isOk());
    }

    @Test
    void coordinatesOutOfRangeAreRejected() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", bearer(rider.token()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":91,\"lng\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anonymousPingIsUnauthorized() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9,\"lng\":77.6}"))
                .andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- offline detection

    @Test
    void riderWithoutPresenceIsOfflineAfterTtl() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        pingOk(rider.id(), rider.token(), 12.9716, 77.5946);

        // Simulate the 60 s window elapsing by expiring the presence key, exactly as Redis
        // would after offline-after-seconds without a fresh ping.
        redis.delete(RiderRedisKeys.presence(UUID.fromString(rider.id())));

        mockMvc.perform(get("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", bearer(rider.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.online").value(false));
    }

    @Test
    void stalePresenceValueIsTreatedAsOffline() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        pingOk(rider.id(), rider.token(), 12.9716, 77.5946);
        UUID id = UUID.fromString(rider.id());
        // A presence value older than the offline window (TTL alone would already have
        // expired it; this proves the age check also holds if the key lingers).
        String stale = RiderLocationService.presenceValue(12.9, 77.6,
                Instant.now().minusSeconds(300));
        redis.opsForValue().set(RiderRedisKeys.presence(id), stale);

        mockMvc.perform(get("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.online").value(false));
    }

    @Test
    void goingOfflineRemovesThePresenceKeyImmediately() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        pingOk(rider.id(), rider.token(), 12.9716, 77.5946);

        mockMvc.perform(post("/api/riders/" + rider.id() + "/offline")
                        .header("Authorization", bearer(rider.token())))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", bearer(rider.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.online").value(false));
    }

    @Test
    void sweeperMarksStaleRidersOfflineInDatabase() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        pingOk(rider.id(), rider.token(), 12.9716, 77.5946);

        UUID id = UUID.fromString(rider.id());
        Rider row = riderRepository.findById(id).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(Rider.Status.ONLINE, row.getStatus());

        // Age the row past the offline window, drop presence, then run the real sweep.
        row.applyLocation(row.getLastLat(), row.getLastLng(), Instant.now().minusSeconds(300));
        riderRepository.save(row);
        redis.delete(RiderRedisKeys.presence(id));

        sweeper.sweep();

        Rider swept = riderRepository.findById(id).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(Rider.Status.OFFLINE, swept.getStatus());
    }

    // ---------------------------------------------------------------- GEO search

    @Test
    void nearbySearchReturnsNearestOnlineRiderFirst() throws Exception {
        RiderFixture near = provisionOnlineRider();
        RiderFixture far = provisionOnlineRider();
        pingOk(near.id(), near.token(), 12.9352, 77.6245);   // at the query point
        pingOk(far.id(), far.token(), 12.9652, 77.6045);     // ~4 km away

        MvcResult result = mockMvc.perform(get("/api/riders/nearby")
                        .param("lat", "12.9352")
                        .param("lng", "77.6245")
                        .param("radiusMeters", "5000")
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode list = read(result);
        int nearIndex = indexOf(list, near.id());
        int farIndex = indexOf(list, far.id());
        org.junit.jupiter.api.Assertions.assertTrue(nearIndex >= 0, "near rider must be listed");
        org.junit.jupiter.api.Assertions.assertTrue(farIndex >= 0, "far rider must be listed");
        org.junit.jupiter.api.Assertions.assertTrue(nearIndex < farIndex,
                "nearest rider must sort first");
        for (int i = 1; i < list.size(); i++) {
            org.junit.jupiter.api.Assertions.assertTrue(
                    list.get(i - 1).get("distanceMeters").asDouble()
                            <= list.get(i).get("distanceMeters").asDouble(),
                    "distances must be non-decreasing");
        }
    }

    /** Index of a rider id in the nearby list, or -1. Sibling tests leave riders in Redis. */
    private static int indexOf(JsonNode list, String riderId) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).get("riderId").asText().equals(riderId)) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void offlineRidersAreExcludedFromNearbySearch() throws Exception {
        RiderFixture online = provisionOnlineRider();
        RiderFixture offline = provisionOnlineRider();
        pingOk(online.id(), online.token(), 12.9352, 77.6245);
        pingOk(offline.id(), offline.token(), 12.9352, 77.6245);
        redis.delete(RiderRedisKeys.presence(UUID.fromString(offline.id())));

        MvcResult result = mockMvc.perform(get("/api/riders/nearby")
                        .param("lat", "12.9352")
                        .param("lng", "77.6245")
                        .param("radiusMeters", "5000")
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode list = read(result);
        org.junit.jupiter.api.Assertions.assertTrue(
                list.toString().contains(online.id()), "online rider must be listed");
        org.junit.jupiter.api.Assertions.assertFalse(
                list.toString().contains(offline.id()), "presence-less rider must be excluded");
    }

    @Test
    void ridersAtCapacityAreExcludedFromNearbySearch() throws Exception {
        RiderFixture full = new RiderFixture(provisionRider("Full", 1));
        pingOk(full.id(), full.token(), 12.9352, 77.6245);

        // Fill the rider to capacity through the repository (load changes come from dispatch,
        // which does not exist yet).
        Rider row = riderRepository.findById(UUID.fromString(full.id())).orElseThrow();
        row.incrementLoad();
        riderRepository.save(row);

        MvcResult result = mockMvc.perform(get("/api/riders/nearby")
                        .param("lat", "12.9352")
                        .param("lng", "77.6245")
                        .param("radiusMeters", "5000")
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertFalse(
                read(result).toString().contains(full.id()),
                "a rider at capacity must not be offered more work");
    }

    @Test
    void radiusBeyondConfiguredMaximumIsRejected() throws Exception {
        mockMvc.perform(get("/api/riders/nearby")
                        .param("lat", "12.9352")
                        .param("lng", "77.6245")
                        .param("radiusMeters", "999999")
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void customersCannotQueryNearbyRiders() throws Exception {
        String email = uniqueEmail("cust");
        registerCustomer(email, DEFAULT_PASSWORD, "Cust");

        mockMvc.perform(get("/api/riders/nearby")
                        .param("lat", "12.9352")
                        .param("lng", "77.6245")
                        .header("Authorization", bearer(login(email, DEFAULT_PASSWORD)
                                .get("accessToken").asText())))
                .andExpect(status().isForbidden());
    }

    @Test
    void ridersCannotQueryNearbySearch() throws Exception {
        RiderFixture rider = provisionOnlineRider();
        mockMvc.perform(get("/api/riders/nearby")
                        .param("lat", "12.9352")
                        .param("lng", "77.6245")
                        .header("Authorization", bearer(rider.token())))
                .andExpect(status().isForbidden());
    }
}
