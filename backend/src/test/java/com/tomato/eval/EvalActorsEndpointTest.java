package com.tomato.eval;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.integration.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * The evaluation endpoint must not exist on a default deployment:
 * {@code EVAL_ACTORS_ENABLED} defaults to false, so a valid request is answered
 * with the standard 404 envelope rather than provisioning anything.
 */
class EvalActorsEndpointTest extends IntegrationTest {

    private static Map<String, Object> validRequest() {
        return Map.of(
                "riders", 1,
                "restaurants", 1,
                "customers", 1,
                "near", Map.of("lat", 12.9716, "lng", 77.5946),
                "rider_capacity", 2);
    }

    @Test
    void disabledByDefaultAndAnsweredWith404() throws Exception {
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }
}
