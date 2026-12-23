package com.tomato.payment;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.integration.IntegrationTest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class PaymentWebhookIntegrationTest extends IntegrationTest {

    private record PendingOrder(String orderId, long total, String customerToken,
                                String restaurantToken, String menuItemId) {}

    private PendingOrder pendingOrder() throws Exception {
        var restaurant = provisionRestaurant("Webhook Diner");
        String menuItemId = addMenuItem(restaurant.get("token").asText(), "Masala Dosa", 18000);
        String customerToken = registerCustomer(uniqueEmail("payer"), DEFAULT_PASSWORD, "Payer");
        JsonNode order = placeOrder(customerToken, restaurant.get("id").asText(), menuItemId, 1);
        return new PendingOrder(order.get("id").asText(), order.get("total").asLong(),
                customerToken, restaurant.get("token").asText(), menuItemId);
    }

    @Test
    void validSignatureMarksOrderPaid() throws Exception {
        PendingOrder order = pendingOrder();
        String body = webhookBody("evt-" + UUID.randomUUID(), "payment.succeeded",
                order.orderId(), order.total());

        var result = sendWebhook(body,
                signedWebhookHeader(Instant.now().getEpochSecond(), body));

        org.assertj.core.api.Assertions.assertThat(result.getResponse().getStatus()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(read(result).get("status").asText())
                .isEqualTo("processed");

        mockMvc.perform(get("/api/orders/" + order.orderId())
                        .header("Authorization", bearer(order.customerToken())))
                .andExpect(jsonPathStatus("PAID"));
    }

    private static org.springframework.test.web.servlet.ResultMatcher jsonPathStatus(
            String paymentStatus) {
        return org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.paymentStatus").value(paymentStatus);
    }

    @Test
    void rejectsMissingAndForgedSignatures() throws Exception {
        PendingOrder order = pendingOrder();
        String body = webhookBody("evt-forged", "payment.succeeded", order.orderId(),
                order.total());

        // No signature at all.
        org.assertj.core.api.Assertions
                .assertThat(sendWebhook(body, null).getResponse().getStatus()).isEqualTo(401);

        // Signature computed for a different body (tampered amount).
        String tampered = body.replace(String.valueOf(order.total()),
                String.valueOf(order.total() + 1));
        String signature = signedWebhookHeader(Instant.now().getEpochSecond(), body);
        org.assertj.core.api.Assertions
                .assertThat(sendWebhook(tampered, signature).getResponse().getStatus())
                .isEqualTo(401);

        // Structurally valid but wrong secret.
        org.assertj.core.api.Assertions
                .assertThat(sendWebhook(body, "t=" + Instant.now().getEpochSecond()
                        + ",v1=" + "0".repeat(64)).getResponse().getStatus()).isEqualTo(401);

        mockMvc.perform(get("/api/orders/" + order.orderId())
                        .header("Authorization", bearer(order.customerToken())))
                .andExpect(jsonPathStatus("PENDING"));
    }

    @Test
    void rejectsStaleTimestamps() throws Exception {
        PendingOrder order = pendingOrder();
        String body = webhookBody("evt-stale", "payment.succeeded", order.orderId(), order.total());
        long stale = Instant.now().getEpochSecond() - 3600;

        org.assertj.core.api.Assertions
                .assertThat(sendWebhook(body, signedWebhookHeader(stale, body))
                        .getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void replayedEventIsAcknowledgedWithoutReprocessing() throws Exception {
        PendingOrder order = pendingOrder();
        String eventId = "evt-replay-" + UUID.randomUUID();
        String body = webhookBody(eventId, "payment.succeeded", order.orderId(), order.total());
        String signature = signedWebhookHeader(Instant.now().getEpochSecond(), body);

        var first = sendWebhook(body, signature);
        var second = sendWebhook(body, signature);

        org.assertj.core.api.Assertions.assertThat(first.getResponse().getStatus()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(read(first).get("status").asText())
                .isEqualTo("processed");
        org.assertj.core.api.Assertions.assertThat(second.getResponse().getStatus()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(read(second).get("status").asText())
                .isEqualTo("duplicate");

        JsonNode view = read(mockMvc.perform(get("/api/orders/" + order.orderId())
                        .header("Authorization", bearer(order.customerToken()))).andReturn());
        long paymentEvents = 0;
        for (JsonNode event : view.get("events")) {
            if ("PAYMENT_SUCCEEDED".equals(event.get("type").asText())) {
                paymentEvents++;
            }
        }
        org.assertj.core.api.Assertions.assertThat(paymentEvents).isEqualTo(1);
    }

    @Test
    void amountMismatchIsRejectedAndNotProcessed() throws Exception {
        PendingOrder order = pendingOrder();
        String body = webhookBody("evt-amount", "payment.succeeded", order.orderId(),
                order.total() + 500);
        String signature = signedWebhookHeader(Instant.now().getEpochSecond(), body);

        var result = sendWebhook(body, signature);
        org.assertj.core.api.Assertions.assertThat(result.getResponse().getStatus()).isEqualTo(400);

        mockMvc.perform(get("/api/orders/" + order.orderId())
                        .header("Authorization", bearer(order.customerToken())))
                .andExpect(jsonPathStatus("PENDING"));

        // The event id was not consumed: a corrected event with the same id still processes.
        String corrected = webhookBody("evt-amount", "payment.succeeded", order.orderId(),
                order.total());
        var retry = sendWebhook(corrected,
                signedWebhookHeader(Instant.now().getEpochSecond(), corrected));
        org.assertj.core.api.Assertions.assertThat(retry.getResponse().getStatus()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(read(retry).get("status").asText())
                .isEqualTo("processed");
    }

    @Test
    void rejectsUnknownOrderAndMalformedBody() throws Exception {
        String ghostOrder = webhookBody("evt-ghost", "payment.succeeded",
                UUID.randomUUID().toString(), 1000);
        var ghost = sendWebhook(ghostOrder,
                signedWebhookHeader(Instant.now().getEpochSecond(), ghostOrder));
        org.assertj.core.api.Assertions.assertThat(ghost.getResponse().getStatus()).isEqualTo(404);

        String malformed = "not-json";
        var bad = sendWebhook(malformed,
                signedWebhookHeader(Instant.now().getEpochSecond(), malformed));
        org.assertj.core.api.Assertions.assertThat(bad.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void unknownEventTypeIsAcknowledgedWithoutSideEffects() throws Exception {
        PendingOrder order = pendingOrder();
        String body = webhookBody("evt-other", "payout.created", order.orderId(), order.total());

        var result = sendWebhook(body,
                signedWebhookHeader(Instant.now().getEpochSecond(), body));

        org.assertj.core.api.Assertions.assertThat(result.getResponse().getStatus()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(read(result).get("status").asText())
                .isEqualTo("ignored");

        mockMvc.perform(get("/api/orders/" + order.orderId())
                        .header("Authorization", bearer(order.customerToken())))
                .andExpect(jsonPathStatus("PENDING"));
    }

    @Test
    void failedPaymentBlocksRestaurantAcceptance() throws Exception {
        PendingOrder order = pendingOrder();
        String body = webhookBody("evt-fail", "payment.failed", order.orderId(), order.total());

        var result = sendWebhook(body,
                signedWebhookHeader(Instant.now().getEpochSecond(), body));
        org.assertj.core.api.Assertions.assertThat(result.getResponse().getStatus()).isEqualTo(200);

        mockMvc.perform(get("/api/orders/" + order.orderId())
                        .header("Authorization", bearer(order.customerToken())))
                .andExpect(jsonPathStatus("FAILED"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/orders/" + order.orderId() + "/status")
                        .header("Authorization", bearer(order.restaurantToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .status().isConflict());
    }
}
