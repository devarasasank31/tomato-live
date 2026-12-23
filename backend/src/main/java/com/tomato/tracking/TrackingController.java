package com.tomato.tracking;

import com.tomato.auth.JwtAuthFilter;
import com.tomato.order.OrderService;
import com.tomato.order.OrderViews;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-sent order tracking. Access rules are identical to {@code GET
 * /api/orders/{id}} — the snapshot is produced by the same visibility-checked
 * read, and only then is the subscriber attached.
 */
@RestController
@RequestMapping("/api/orders")
@Tag(name = "Tracking", description = "Live order tracking over server-sent events")
@SecurityRequirement(name = "bearerAuth")
public class TrackingController {

    private final OrderService orderService;
    private final OrderTrackingHub hub;

    public TrackingController(OrderService orderService, OrderTrackingHub hub) {
        this.orderService = orderService;
        this.hub = hub;
    }

    @GetMapping("/{id}/track")
    @Operation(summary = "Subscribe to live tracking (events: snapshot, status, "
            + "assigned, rider; comment heartbeat every 15 s)")
    public SseEmitter track(@PathVariable UUID id) {
        // Subscribe before reading the snapshot so no event committed after the
        // read can be lost; a rejected caller is detached again immediately.
        SseEmitter emitter = hub.subscribe(id);
        OrderViews.OrderView snapshot;
        try {
            snapshot = orderService.get(JwtAuthFilter.principal(), id);
        } catch (RuntimeException ex) {
            hub.unsubscribe(id, emitter);
            throw ex;
        }
        try {
            emitter.send(SseEmitter.event().name("snapshot")
                    .data(snapshot, MediaType.APPLICATION_JSON));
        } catch (IOException ex) {
            hub.unsubscribe(id, emitter);
            emitter.complete();
        }
        return emitter;
    }
}
