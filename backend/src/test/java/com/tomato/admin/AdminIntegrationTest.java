package com.tomato.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.auth.User;
import com.tomato.auth.UserRepository;
import com.tomato.common.security.Role;
import com.tomato.integration.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;

class AdminIntegrationTest extends IntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String adminToken;

    @BeforeEach
    void createAdmin() throws Exception {
        if (!userRepository.existsByEmail("admin@tomato.test")) {
            userRepository.save(new User("admin@tomato.test",
                    passwordEncoder.encode("admin-pass-123"), Role.ADMIN, "Ops Admin"));
        }
        adminToken = login("admin@tomato.test", "admin-pass-123").get("accessToken").asText();
    }

    @Test
    void adminProvisionsRestaurantAndRiderWithWorkingTokens() throws Exception {
        MvcResult restaurant = mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "resto@tomato.test", "password", "resto-pass-123",
                                "displayName", "Resto Owner", "name", "Biryani Blues",
                                "address", "12 MG Road", "lat", 12.9716, "lng", 77.5946))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();
        String restaurantToken = read(restaurant).get("token").asText();

        MvcResult rider = mockMvc.perform(post("/api/admin/riders")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "rider@tomato.test", "password", "rider-pass-123",
                                "displayName", "Ravi", "name", "Ravi Kumar", "capacity", 2))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();
        String riderToken = read(rider).get("token").asText();

        mockMvc.perform(get("/api/auth/me").header("Authorization", bearer(restaurantToken)))
                .andExpect(jsonPath("$.role").value("RESTAURANT"));

        mockMvc.perform(get("/api/auth/me").header("Authorization", bearer(riderToken)))
                .andExpect(jsonPath("$.role").value("RIDER"));
    }

    @Test
    void rejectsDuplicateActorEmail() throws Exception {
        var request = Map.of("email", "dup@tomato.test", "password", "resto-pass-123",
                "displayName", "Owner", "name", "Cafe", "address", "Addr",
                "lat", 12.9, "lng", 77.5);

        mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict());
    }

    @Test
    void rejectsInvalidRiderCapacityAndCoordinates() throws Exception {
        mockMvc.perform(post("/api/admin/riders")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"r1@t.test\",\"password\":\"long-enough-pass\","
                                + "\"displayName\":\"R\",\"name\":\"R\",\"capacity\":0}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"r2@t.test\",\"password\":\"long-enough-pass\","
                                + "\"displayName\":\"R\",\"name\":\"C\",\"address\":\"A\","
                                + "\"lat\":91,\"lng\":77.5}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void forbidsNonAdminFromProvisioningAndListing() throws Exception {
        String customer = registerCustomer("noclass@tomato.test", "customer-pass", "Cust");

        mockMvc.perform(post("/api/admin/riders")
                        .header("Authorization", bearer(customer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"x@t.test\",\"password\":\"long-enough-pass\","
                                + "\"displayName\":\"X\",\"name\":\"X\",\"capacity\":1}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/admin/actors").header("Authorization", bearer(customer)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/admin/actors"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listsProvisionedActors() throws Exception {
        mockMvc.perform(post("/api/admin/riders")
                        .header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"list-rider@t.test\",\"password\":\"long-enough-pass\","
                                + "\"displayName\":\"R\",\"name\":\"List Rider\",\"capacity\":3}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/actors").header("Authorization", bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.email == 'list-rider@t.test')]").exists())
                .andExpect(jsonPath("$[?(@.email == 'admin@tomato.test')]").exists());
    }
}
