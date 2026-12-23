package com.tomato.order;

import com.tomato.auth.JwtAuthFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Order creation, lifecycle transitions and history")
@SecurityRequirement(name = "bearerAuth")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Place an order (server-side pricing, optional Idempotency-Key header)")
    public OrderViews.OrderView create(
            @Valid @RequestBody OrderDtos.CreateOrderRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return orderService.create(JwtAuthFilter.principal(), request, idempotencyKey);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Fetch one order with its event history (ownership enforced)")
    public OrderViews.OrderView get(@PathVariable UUID id) {
        return orderService.get(JwtAuthFilter.principal(), id);
    }

    @GetMapping
    @Operation(summary = "List orders visible to the caller")
    public List<OrderViews.OrderView> list(
            @RequestParam(name = "status", required = false) String status) {
        return orderService.list(JwtAuthFilter.principal(), status);
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Advance an order through its state machine (409 on illegal transitions)")
    public OrderViews.OrderView transition(@PathVariable UUID id,
                                           @Valid @RequestBody OrderDtos.StatusRequest request) {
        return orderService.transition(JwtAuthFilter.principal(), id, request);
    }
}
