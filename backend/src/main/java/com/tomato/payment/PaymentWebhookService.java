package com.tomato.payment;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.ApiException;
import com.tomato.order.Order;
import com.tomato.order.OrderEvent;
import com.tomato.order.OrderEventRepository;
import com.tomato.order.OrderRepository;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Processes signed provider webhooks. Processing is idempotent per event id, verifies the amount
 * against the stored payment, and only then marks the order paid — acceptance by the restaurant
 * remains a separate, explicit step.
 */
@Service
public class PaymentWebhookService {

    public static final String TYPE_SUCCEEDED = "payment.succeeded";
    public static final String TYPE_FAILED = "payment.failed";

    public record WebhookData(@JsonProperty("order_id") String orderId, long amount) {}

    public record WebhookPayload(String id, String type, WebhookData data) {}

    public record WebhookResult(String eventId, String status, String orderId) {}

    private final WebhookSignature signature;
    private final ObjectMapper objectMapper;
    private final WebhookEventRepository eventRepository;
    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final PaymentRepository paymentRepository;
    private final TransactionTemplate transactionTemplate;

    public PaymentWebhookService(WebhookSignature signature, ObjectMapper objectMapper,
                                 WebhookEventRepository eventRepository,
                                 OrderRepository orderRepository,
                                 OrderEventRepository orderEventRepository,
                                 PaymentRepository paymentRepository,
                                 PlatformTransactionManager transactionManager) {
        this.signature = signature;
        this.objectMapper = objectMapper;
        this.eventRepository = eventRepository;
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.paymentRepository = paymentRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public WebhookResult process(String rawBody, String signatureHeader) {
        signature.verify(rawBody, signatureHeader);
        WebhookPayload payload = parse(rawBody);

        try {
            return transactionTemplate.execute(status -> handle(payload, rawBody));
        } catch (DataIntegrityViolationException ex) {
            if (eventRepository.existsById(payload.id())) {
                return new WebhookResult(payload.id(), "duplicate", payload.data().orderId());
            }
            throw ex;
        }
    }

    private WebhookResult handle(WebhookPayload payload, String rawBody) {
        UUID orderId = UUID.fromString(payload.data().orderId());
        WebhookEvent event = eventRepository.saveAndFlush(
                new WebhookEvent(payload.id(), payload.type(), orderId, rawBody));

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found for event "
                        + payload.id()));
        Payment payment = paymentRepository.findByOrderId(orderId)
                .orElseThrow(() -> ApiException.notFound("Payment not found for order " + orderId));

        switch (payload.type()) {
            case TYPE_SUCCEEDED -> {
                requireMatchingAmount(payment, payload);
                payment.markPaid(payload.id());
                order.markPaid();
                orderEventRepository.save(new OrderEvent(orderId, OrderEvent.Type.PAYMENT_SUCCEEDED,
                        null, null, "SYSTEM", null, "Payment confirmed"));
            }
            case TYPE_FAILED -> {
                requireMatchingAmount(payment, payload);
                payment.markFailed(payload.id());
                order.markPaymentFailed();
                orderEventRepository.save(new OrderEvent(orderId, OrderEvent.Type.PAYMENT_FAILED,
                        null, null, "SYSTEM", null, "Payment failed"));
            }
            default -> {
                // Known signature, unhandled event type: acknowledge without side effects.
                event.markProcessed();
                eventRepository.save(event);
                return new WebhookResult(payload.id(), "ignored", payload.data().orderId());
            }
        }

        event.markProcessed();
        eventRepository.save(event);
        return new WebhookResult(payload.id(), "processed", payload.data().orderId());
    }

    private static void requireMatchingAmount(Payment payment, WebhookPayload payload) {
        if (payload.data().amount() != payment.getAmountCents()) {
            throw ApiException.badRequest("Webhook amount " + payload.data().amount()
                    + " does not match payment amount " + payment.getAmountCents());
        }
    }

    private WebhookPayload parse(String rawBody) {
        WebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, WebhookPayload.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw ApiException.badRequest("Webhook body is not valid JSON");
        }
        if (payload.id() == null || payload.id().isBlank() || payload.type() == null
                || payload.type().isBlank()) {
            throw ApiException.badRequest("Webhook body must include id and type");
        }
        if (payload.data() == null || payload.data().orderId() == null
                || payload.data().orderId().isBlank()) {
            throw ApiException.badRequest("Webhook body must include data.order_id");
        }
        try {
            UUID.fromString(payload.data().orderId());
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("data.order_id must be a UUID");
        }
        return payload;
    }

    /** True when a payment.succeeded event has already been processed for this order. */
    public boolean isPaidByWebhook(UUID orderId) {
        return eventRepository.existsByOrderIdAndEventTypeAndProcessedAtIsNotNull(orderId,
                TYPE_SUCCEEDED);
    }
}
