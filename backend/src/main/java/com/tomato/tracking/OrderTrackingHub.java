package com.tomato.tracking;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * In-memory registry of live SSE subscribers, keyed by order id.
 *
 * <p>One emitter failure never affects the others: dead connections are dropped on
 * send and a periodic comment frame both keeps intermediaries from idling the
 * connection out and reaps emitters whose client vanished without a close event.
 */
@Component
public class OrderTrackingHub {

    private static final Logger log = LoggerFactory.getLogger(OrderTrackingHub.class);

    /** Generous ceiling; the client is expected to reconnect on its own schedule. */
    static final long EMITTER_TIMEOUT_MS = 30 * 60_000L;

    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> subscribers =
            new ConcurrentHashMap<>();

    public SseEmitter subscribe(UUID orderId) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        subscribers.computeIfAbsent(orderId, id -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> unsubscribe(orderId, emitter));
        emitter.onTimeout(() -> {
            unsubscribe(orderId, emitter);
            safeComplete(emitter);
        });
        emitter.onError(error -> unsubscribe(orderId, emitter));
        return emitter;
    }

    public void unsubscribe(UUID orderId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                subscribers.remove(orderId, list);
            }
        }
    }

    /** Sends one named event with a JSON payload to every live subscriber of the order. */
    public void send(UUID orderId, String event, Object payload) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(orderId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name(event)
                        .data(payload, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException ex) {
                log.debug("dropping dead tracking subscriber for order {}: {}",
                        orderId, ex.getMessage());
                unsubscribe(orderId, emitter);
                safeComplete(emitter);
            }
        }
    }

    /** Total live connections; used to skip work when nobody is watching. */
    public int subscriberCount() {
        return subscribers.values().stream().mapToInt(CopyOnWriteArrayList::size).sum();
    }

    public boolean hasSubscribers(UUID orderId) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(orderId);
        return list != null && !list.isEmpty();
    }

    /** Comment frames keep the connection warm and surface silently-dead clients. */
    @Scheduled(fixedDelay = 15_000)
    public void heartbeat() {
        subscribers.forEach((orderId, list) -> {
            for (SseEmitter emitter : list) {
                try {
                    emitter.send(SseEmitter.event().comment("hb"));
                } catch (IOException | IllegalStateException ex) {
                    unsubscribe(orderId, emitter);
                    safeComplete(emitter);
                }
            }
        });
    }

    private static void safeComplete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Already completed by the container; nothing to do.
        }
    }
}
