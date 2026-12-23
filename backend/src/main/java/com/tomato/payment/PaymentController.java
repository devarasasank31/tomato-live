package com.tomato.payment;

import com.tomato.auth.JwtAuthFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "Signed provider webhooks and payment status reads")
public class PaymentController {

    public record PaymentView(String orderId, String status, long amount, String currency) {}

    private final PaymentWebhookService webhookService;
    private final PaymentRepository paymentRepository;
    private final com.tomato.order.OrderService orderService;

    public PaymentController(PaymentWebhookService webhookService,
                            PaymentRepository paymentRepository,
                            com.tomato.order.OrderService orderService) {
        this.webhookService = webhookService;
        this.paymentRepository = paymentRepository;
        this.orderService = orderService;
    }

    @PostMapping("/webhook")
    @Operation(summary = "Receive a signed payment event (X-Signature: t=<unix>,v1=<hex>)")
    @ResponseStatus(HttpStatus.OK)
    public PaymentWebhookService.WebhookResult webhook(
            @RequestBody String rawBody,
            @RequestHeader(value = "X-Signature", required = false) String signature) {
        return webhookService.process(rawBody, signature);
    }

    @GetMapping("/orders/{orderId}")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Payment status for an order the caller can see")
    public PaymentView forOrder(@PathVariable UUID orderId) {
        var principal = JwtAuthFilter.principal();
        // Reuses the order ownership rules (customer, own restaurant or assigned rider).
        orderService.get(principal, orderId);
        Payment payment = paymentRepository.findByOrderId(orderId)
                .orElseThrow(() -> com.tomato.common.ApiException.notFound("Payment not found"));
        return new PaymentView(orderId.toString(), payment.getStatus().name(),
                payment.getAmountCents(), payment.getCurrency());
    }
}
