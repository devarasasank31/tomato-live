package com.tomato.dispatch;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.config.AppProperties;
import com.tomato.integration.IntegrationTest;
import com.tomato.order.OrderEvent;
import com.tomato.order.OrderEventRepository;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.rider.Rider;
import com.tomato.rider.RiderRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Phase 4: transactional outbox → Redis Stream → dispatch worker → rider offers,
 * against real PostgreSQL and Redis containers.
 *
 * <p>Each test provisions a restaurant at its own remote coordinate pair (~5.5 km
 * apart) and pings its rider exactly there, so riders left over from sibling tests
 * can never wander into this test's 2.5 km dispatch radius. The schedulers run in
 * the background like production, so assertions wait for effects instead of
 * assuming a quiet system.
 */
class DispatchIntegrationTest extends IntegrationTest {

    private static final AtomicLong COORD_SEQUENCE = new AtomicLong();

    @Autowired private DispatchOutboxRepository outboxRepository;
    @Autowired private RiderOfferRepository offerRepository;
    @Autowired private DispatchDeadLetterRepository deadLetterRepository;
    @Autowired private DispatchService dispatchService;
    @Autowired private DispatchWorker worker;
    @Autowired private OfferExpirySweep expirySweep;
    @Autowired private OrderEventRepository eventRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private RiderRepository riderRepository;
    @Autowired private StringRedisTemplate redis;
    @Autowired private AppProperties properties;

    // ---------------------------------------------------------------- fixtures

    private record Scenario(String customerToken, String restaurantId, String restaurantToken,
                            String menuItemId, double lat, double lng) {}

    /** Remote, unique coordinates: far from Bangalore test traffic and from siblings. */
    private double[] remoteCoords() {
        long n = COORD_SEQUENCE.incrementAndGet();
        return new double[]{64.0 + n * 0.05, -21.0 + n * 0.05};
    }

    private Scenario scenario() throws Exception {
        double[] coords = remoteCoords();
        MvcResult result = mockMvc.perform(post("/api/admin/restaurants")
                        .header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", uniqueEmail("resto"), "password", DEFAULT_PASSWORD,
                                "displayName", "Owner", "name", "Dispatch Kitchen",
                                "address", "1 Storgata", "lat", coords[0], "lng", coords[1]))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode restaurant = read(result);
        String menuItemId = addMenuItem(restaurant.get("token").asText(), "Thali", 20000);
        String customerToken = registerCustomer(uniqueEmail("cust"), DEFAULT_PASSWORD, "Nora");
        return new Scenario(customerToken, restaurant.get("id").asText(),
                restaurant.get("token").asText(), menuItemId, coords[0], coords[1]);
    }

    /** Provisions a rider and pins their live location to the given point. */
    private JsonNode riderAt(double lat, double lng, int capacity) throws Exception {
        JsonNode rider = provisionRider("Rider", capacity);
        mockMvc.perform(post("/api/riders/" + rider.get("id").asText() + "/location")
                        .header("Authorization", bearer(rider.get("token").asText()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("lat", lat, "lng", lng))))
                .andExpect(status().isOk());
        return rider;
    }

    private JsonNode transition(String token, String orderId, String status) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"" + status + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return read(result);
    }

    /** Full happy path to READY: place → pay → restaurant accepts → ready. */
    private JsonNode readyOrder(Scenario s) throws Exception {
        JsonNode order = placeOrder(s.customerToken(), s.restaurantId(), s.menuItemId(), 1);
        String orderId = order.get("id").asText();
        payOrder(orderId, order.get("total").asLong(), "evt-" + UUID.randomUUID());
        transition(s.restaurantToken(), orderId, "ACCEPTED");
        return transition(s.restaurantToken(), orderId, "READY");
    }

    private static void await(String message, BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        org.junit.jupiter.api.Assertions.fail(message);
    }

    private UUID orderId(JsonNode order) {
        return UUID.fromString(order.get("id").asText());
    }

    private long offerCount(UUID order, RiderOffer.Status status) {
        return offerRepository.countByOrderIdAndStatus(order, status);
    }

    private boolean hasEvent(UUID order, OrderEvent.Type type) {
        return eventRepository.findByOrderIdOrderByOccurredAtAsc(order).stream()
                .anyMatch(event -> event.getEventType() == type);
    }

    private Rider row(UUID riderId) {
        return riderRepository.findById(riderId).orElseThrow();
    }

    /**
     * Payload attempt check. The payload column is JSONB, which PostgreSQL
     * re-serializes as {@code {"attempt": 1}} (space after the colon), so string
     * containment on the raw text is unreliable — parse it instead.
     */
    private boolean payloadHasAttempt(DispatchOutbox row, int attempt) {
        try {
            return objectMapper.readTree(row.getPayload()).path("attempt").asInt(-1) == attempt;
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean hasRetryRow(UUID order, int attempt) {
        return outboxRepository.findByAggregateIdOrderByCreatedAtAsc(order).stream()
                .anyMatch(row -> payloadHasAttempt(row, attempt));
    }

    // ---------------------------------------------------------------- outbox → stream → worker

    @Test
    void readyTransitionEnqueuesDispatchAndWorkerStartsIt() throws Exception {
        Scenario s = scenario();
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);

        // The outbox row commits atomically with the READY transition...
        await("outbox row for READY order", () -> outboxRepository.countByAggregateId(id) >= 1);
        // ...and the relay → stream → worker path records the dispatch start.
        await("DISPATCH_STARTED event", () -> hasEvent(id, OrderEvent.Type.DISPATCH_STARTED));
        // No rider at this restaurant yet, so round 1 scheduled a retry row.
        await("retry outbox row", () -> hasRetryRow(id, 1));
    }

    @Test
    void pipelineCreatesOfferForNearestRiderAndPublishesIt() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.lat(), s.lng(), 2);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);

        await("pending offer for the order",
                () -> offerCount(id, RiderOffer.Status.PENDING) == 1);
        RiderOffer offer = offerRepository.findByOrderIdAndStatus(id,
                RiderOffer.Status.PENDING).orElseThrow();
        org.assertj.core.api.Assertions.assertThat(offer.getRiderId()).isEqualTo(riderId);
        org.assertj.core.api.Assertions.assertThat(offer.getAttempt()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(offer.getExpiresAt())
                .isAfter(Instant.now().plusSeconds(properties.dispatch().offerTtlSeconds() - 5));

        // The relay marked the original outbox row published.
        await("outbox row published",
                () -> outboxRepository.countByAggregateIdAndPublishedAtIsNull(id) == 0);

        // The rider sees the offer in their inbox (exact brief contract).
        await("offer visible in rider inbox", () -> {
            try {
                MvcResult result = mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                                .header("Authorization", bearer(rider.get("token").asText())))
                        .andExpect(status().isOk())
                        .andReturn();
                JsonNode root = read(result);
                if (!root.has("offers") || root.get("offers").isEmpty()) {
                    return false;
                }
                JsonNode first = root.get("offers").get(0);
                return first.has("offer_id")
                        && order.get("id").asText().equals(first.get("order_id").asText());
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    @Test
    void duplicateDispatchDeliveriesCreateExactlyOneOffer() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.lat(), s.lng(), 2);
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);

        // Two deliveries of the same event (relay crash between XADD and mark, or a
        // redelivered stream record) must collapse to a single live offer.
        dispatchService.dispatchReadyOrder(id, 0);
        dispatchService.dispatchReadyOrder(id, 0);

        org.assertj.core.api.Assertions
                .assertThat(offerCount(id, RiderOffer.Status.PENDING)).isEqualTo(1);
        RiderOffer offer = offerRepository.findByOrderIdAndStatus(id,
                RiderOffer.Status.PENDING).orElseThrow();
        org.assertj.core.api.Assertions
                .assertThat(offer.getRiderId())
                .isEqualTo(UUID.fromString(rider.get("id").asText()));
    }

    @Test
    void duplicateDispatchDeliveriesQueueExactlyOneRetryPerRound() throws Exception {
        Scenario s = scenario(); // deliberately no rider anywhere near
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);

        // Duplicate deliveries of a no-rider event must not queue the next round
        // twice: duplicated retry rows double every round and grow into an
        // exponential dispatch storm that starves fresh orders of the stream.
        dispatchService.dispatchReadyOrder(id, 0);
        dispatchService.dispatchReadyOrder(id, 0);
        dispatchService.dispatchReadyOrder(id, 1);
        dispatchService.dispatchReadyOrder(id, 1);

        org.assertj.core.api.Assertions
                .assertThat(retryRowCount(id, 1)).isEqualTo(1);
        org.assertj.core.api.Assertions
                .assertThat(retryRowCount(id, 2)).isEqualTo(1);
    }

    private long retryRowCount(UUID order, int attempt) {
        return outboxRepository.findByAggregateIdOrderByCreatedAtAsc(order).stream()
                .filter(row -> payloadHasAttempt(row, attempt)).count();
    }

    // ---------------------------------------------------------------- acceptance

    @Test
    void acceptanceAssignsRiderAndCapacityIsReleasedOnDelivery() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.lat(), s.lng(), 1);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        await("pending offer", () -> offerCount(id, RiderOffer.Status.PENDING) == 1);
        long offerId = offerRepository.findByOrderIdAndStatus(id, RiderOffer.Status.PENDING)
                .orElseThrow().getId();

        mockMvc.perform(post("/api/dispatch/offers/" + offerId + "/accept")
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.orderId").value(id.toString()));

        org.assertj.core.api.Assertions
                .assertThat(orderRepository.findById(id).orElseThrow().getAssignedRiderId())
                .isEqualTo(riderId);
        org.assertj.core.api.Assertions.assertThat(row(riderId).getActiveLoad()).isEqualTo(1);
        org.assertj.core.api.Assertions
                .assertThat(hasEvent(id, OrderEvent.Type.RIDER_ASSIGNED)).isTrue();

        // Terminal states release the capacity that acceptance consumed.
        transition(rider.get("token").asText(), id.toString(), "PICKED_UP");
        transition(rider.get("token").asText(), id.toString(), "DELIVERED");
        org.assertj.core.api.Assertions.assertThat(row(riderId).getActiveLoad()).isEqualTo(0);
        org.assertj.core.api.Assertions
                .assertThat(orderRepository.findById(id).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.DELIVERED);
    }

    @Test
    void concurrentAcceptanceHasExactlyOneWinner() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.lat(), s.lng(), 2);
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        await("pending offer", () -> offerCount(id, RiderOffer.Status.PENDING) == 1);
        long offerId = offerRepository.findByOrderIdAndStatus(id, RiderOffer.Status.PENDING)
                .orElseThrow().getId();
        String url = "/api/dispatch/offers/" + offerId + "/accept";

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return mockMvc.perform(post(url)
                                    .header("Authorization",
                                            bearer(rider.get("token").asText())))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : results) {
                statuses.add(future.get(15, TimeUnit.SECONDS));
            }
            statuses.sort(Integer::compareTo);
            org.assertj.core.api.Assertions.assertThat(statuses).containsExactly(200, 409);
        } finally {
            pool.shutdownNow();
        }

        org.assertj.core.api.Assertions
                .assertThat(offerCount(id, RiderOffer.Status.ACCEPTED)).isEqualTo(1);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        org.assertj.core.api.Assertions.assertThat(row(riderId).getActiveLoad()).isEqualTo(1);
        org.assertj.core.api.Assertions
                .assertThat(orderRepository.findById(id).orElseThrow().getAssignedRiderId())
                .isEqualTo(riderId);
    }

    @Test
    void acceptingExpiredOfferReturnsConflictAndStaysOutOfInbox() throws Exception {
        Scenario s = scenario();
        // Rider pinned far outside the dispatch radius: this test inserts its own
        // offer row, and the background worker must not create a competing PENDING
        // offer for the same order (partial unique index).
        JsonNode rider = riderAt(s.lat() + 0.1, s.lng(), 2);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        RiderOffer expired = offerRepository.save(new RiderOffer(id, riderId, 1,
                Instant.now().minusSeconds(5)));

        mockMvc.perform(post("/api/dispatch/offers/" + expired.getId() + "/accept")
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isConflict());

        // Expired-but-not-yet-swept offers are not offered to the rider inbox either.
        mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers").isEmpty());
        org.assertj.core.api.Assertions
                .assertThat(orderRepository.findById(id).orElseThrow().getAssignedRiderId())
                .isNull();
    }

    @Test
    void anotherRidersOfferIsInvisibleToThisRider() throws Exception {
        Scenario s = scenario();
        JsonNode owner = riderAt(s.lat(), s.lng(), 2);
        JsonNode stranger = riderAt(s.lat() + 0.01, s.lng() + 0.01, 2);
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        await("pending offer", () -> offerCount(id, RiderOffer.Status.PENDING) == 1);
        long offerId = offerRepository.findByOrderIdAndStatus(id, RiderOffer.Status.PENDING)
                .orElseThrow().getId();

        mockMvc.perform(post("/api/dispatch/offers/" + offerId + "/accept")
                        .header("Authorization", bearer(stranger.get("token").asText())))
                .andExpect(status().isNotFound());

        // The rightful owner can still accept it.
        mockMvc.perform(post("/api/dispatch/offers/" + offerId + "/accept")
                        .header("Authorization", bearer(owner.get("token").asText())))
                .andExpect(status().isOk());
    }

    @Test
    void customersCannotAnswerOffers() throws Exception {
        Scenario s = scenario();
        riderAt(s.lat(), s.lng(), 2); // a live offer must exist to answer
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        await("pending offer", () -> offerCount(id, RiderOffer.Status.PENDING) == 1);
        long offerId = offerRepository.findByOrderIdAndStatus(id, RiderOffer.Status.PENDING)
                .orElseThrow().getId();

        mockMvc.perform(post("/api/dispatch/offers/" + offerId + "/accept")
                        .header("Authorization", bearer(s.customerToken())))
                .andExpect(status().isForbidden());
    }

    @Test
    void riderAtCapacityCannotAcceptAnotherOrder() throws Exception {
        Scenario s = scenario();
        // Far from the restaurant: the offer in this test is inserted manually, so
        // the background worker must not be racing to create its own PENDING offer.
        JsonNode rider = riderAt(s.lat() + 0.1, s.lng(), 1);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        RiderOffer offer = offerRepository.save(new RiderOffer(id, riderId, 1,
                Instant.now().plusSeconds(30)));
        // Another acceptance filled the rider between offer and answer. One fetch:
        // a second row() call would return a fresh instance and lose the increment.
        Rider full = row(riderId);
        full.incrementLoad();
        riderRepository.save(full);

        mockMvc.perform(post("/api/dispatch/offers/" + offer.getId() + "/accept")
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isConflict());

        org.assertj.core.api.Assertions.assertThat(row(riderId).getActiveLoad()).isEqualTo(1);
        org.assertj.core.api.Assertions
                .assertThat(orderRepository.findById(id).orElseThrow().getAssignedRiderId())
                .isNull();
        org.assertj.core.api.Assertions
                .assertThat(offerRepository.findById(offer.getId()).orElseThrow().getStatus())
                .isEqualTo(RiderOffer.Status.PENDING);
    }

    // ---------------------------------------------------------------- capacity & retries

    @Test
    void riderAtCapacityIsSkippedAndDispatchRetriesLater() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.lat(), s.lng(), 1);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        Rider full = row(riderId);
        full.incrementLoad();
        riderRepository.save(full);
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);

        // The worker runs, finds no candidate with spare capacity, and schedules
        // round 2 after the configured backoff instead of assigning anyone.
        await("retry round scheduled", () -> hasRetryRow(id, 1));
        org.assertj.core.api.Assertions
                .assertThat(offerCount(id, RiderOffer.Status.PENDING)).isZero();
        DispatchOutbox retry = outboxRepository.findByAggregateIdOrderByCreatedAtAsc(id)
                .stream().filter(r -> payloadHasAttempt(r, 1)).findFirst()
                .orElseThrow();
        org.assertj.core.api.Assertions
                .assertThat(retry.getAvailableAt())
                .isAfter(Instant.now().plusSeconds(
                        properties.dispatch().noRiderRetryMs() / 1000 - 2));
    }

    @Test
    void dispatchGivesUpAfterMaxRoundsAndRecordsFailure() throws Exception {
        Scenario s = scenario(); // deliberately no rider anywhere near
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        await("DISPATCH_STARTED event", () -> hasEvent(id, OrderEvent.Type.DISPATCH_STARTED));

        int maxRounds = (int) properties.dispatch().noRiderMaxAttempts();
        // Fast-forward the retry chain: round maxRounds still finds nobody...
        dispatchService.dispatchReadyOrder(id, maxRounds - 1);
        // ...and the next attempt hits the round limit.
        dispatchService.dispatchReadyOrder(id, maxRounds);

        org.assertj.core.api.Assertions
                .assertThat(hasEvent(id, OrderEvent.Type.DISPATCH_FAILED)).isTrue();
        org.assertj.core.api.Assertions
                .assertThat(offerCount(id, RiderOffer.Status.PENDING)).isZero();
    }

    // ---------------------------------------------------------------- expiry, rejection, cancellation

    @Test
    void expiredOfferIsSweptAndOrderReentersDispatch() throws Exception {
        Scenario s = scenario();
        // Far outside the dispatch radius: the stale offer is inserted manually and
        // the worker must not create a competing PENDING offer for this order.
        JsonNode rider = riderAt(s.lat() + 0.1, s.lng(), 2);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        RiderOffer stale = offerRepository.save(new RiderOffer(id, riderId, 3,
                Instant.now().minusSeconds(1)));

        expirySweep.sweepOnce();

        RiderOffer swept = offerRepository.findById(stale.getId()).orElseThrow();
        org.assertj.core.api.Assertions.assertThat(swept.getStatus())
                .isEqualTo(RiderOffer.Status.EXPIRED);
        org.assertj.core.api.Assertions
                .assertThat(hasEvent(id, OrderEvent.Type.OFFER_EXPIRED)).isTrue();
        // Re-dispatch carries the expired offer's round number into the payload.
        await("re-dispatch outbox row", () -> hasRetryRow(id, 3));
    }

    @Test
    void rejectionReturnsOrderToDispatchImmediately() throws Exception {
        Scenario s = scenario();
        JsonNode rider = riderAt(s.lat(), s.lng(), 2);
        UUID riderId = UUID.fromString(rider.get("id").asText());
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        await("pending offer", () -> offerCount(id, RiderOffer.Status.PENDING) == 1);
        long offerId = offerRepository.findByOrderIdAndStatus(id, RiderOffer.Status.PENDING)
                .orElseThrow().getId();

        mockMvc.perform(post("/api/dispatch/offers/" + offerId + "/reject")
                        .header("Authorization", bearer(rider.get("token").asText())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));

        org.assertj.core.api.Assertions
                .assertThat(offerRepository.findById(offerId).orElseThrow().getStatus())
                .isEqualTo(RiderOffer.Status.REJECTED);
        org.assertj.core.api.Assertions
                .assertThat(hasEvent(id, OrderEvent.Type.OFFER_REJECTED)).isTrue();
        // Immediate (available_at = now) re-dispatch row for the next rider.
        await("re-dispatch outbox row", () -> outboxRepository
                .findByAggregateIdOrderByCreatedAtAsc(id).stream()
                .anyMatch(r -> payloadHasAttempt(r, 1)
                        && r.getEventType().equals(DispatchTypes.ORDER_READY_FOR_DISPATCH)));
        org.assertj.core.api.Assertions.assertThat(riderId).isNotNull();
    }

    @Test
    void cancellingOrderClosesItsLiveOffer() throws Exception {
        Scenario s = scenario();
        riderAt(s.lat(), s.lng(), 2);
        JsonNode order = readyOrder(s);
        UUID id = orderId(order);
        await("pending offer", () -> offerCount(id, RiderOffer.Status.PENDING) == 1);
        long offerId = offerRepository.findByOrderIdAndStatus(id, RiderOffer.Status.PENDING)
                .orElseThrow().getId();

        transition(s.restaurantToken(), id.toString(), "CANCELLED");

        org.assertj.core.api.Assertions
                .assertThat(offerRepository.findById(offerId).orElseThrow().getStatus())
                .isEqualTo(RiderOffer.Status.CANCELLED);
        org.assertj.core.api.Assertions
                .assertThat(offerCount(id, RiderOffer.Status.PENDING)).isZero();
    }

    // ---------------------------------------------------------------- dead letters

    @Test
    void poisonEventIsDeadLetteredAfterMaxDeliveryAttempts() throws Exception {
        int maxAttempts = properties.dispatch().maxDeliveryAttempts();
        long before = deadLetterRepository.countByEventType(
                DispatchTypes.ORDER_READY_FOR_DISPATCH);

        // A record the handler can never succeed on (order id is not a UUID).
        RecordId recordId = redis.<String, String>opsForStream().add(
                DispatchRedisKeys.STREAM, Map.of(
                        "eventType", DispatchTypes.ORDER_READY_FOR_DISPATCH,
                        "aggregateId", UUID.randomUUID().toString(),
                        "payload", "{\"orderId\":\"not-a-uuid\",\"attempt\":0}"));
        // Guarantee at least one delivery attempt (the background worker may have
        // picked the record up already; either way it is pending after this call).
        worker.pollOnce(StreamReadOptions.empty().count(10));

        long deadline = System.currentTimeMillis() + 15_000;
        while (deadLetterRepository.countByEventType(
                DispatchTypes.ORDER_READY_FOR_DISPATCH) == before
                && System.currentTimeMillis() < deadline) {
            // Zero idle time exercises the real XCLAIM redelivery path without
            // waiting for the production retry backoff between attempts.
            worker.reapOnce(Duration.ZERO, 50);
            Thread.sleep(100);
        }
        org.assertj.core.api.Assertions
                .assertThat(deadLetterRepository.countByEventType(
                        DispatchTypes.ORDER_READY_FOR_DISPATCH))
                .isEqualTo(before + 1);

        // The record left the pending list, so it can never block the group again.
        PendingMessages pending = redis.<String, String>opsForStream().pending(
                DispatchRedisKeys.STREAM, properties.dispatch().consumerGroup(),
                Range.unbounded(), 100);
        org.assertj.core.api.Assertions
                .assertThat(pending.stream().noneMatch(m -> m.getId().equals(recordId)))
                .isTrue();
        org.assertj.core.api.Assertions.assertThat(maxAttempts).isEqualTo(5);
    }

    // ---------------------------------------------------------------- restart

    @Test
    void restartedWorkerAttachesToAnExistingConsumerGroup() {
        // A fresh worker starts with no cached group state, exactly like an app
        // restart where the stream and consumer group already exist (BUSYGROUP).
        DispatchWorker restarted = new DispatchWorker(redis, properties, dispatchService,
                deadLetterRepository, objectMapper);

        org.assertj.core.api.Assertions
                .assertThat(restarted.ensureGroup())
                .as("worker must recognise an existing group instead of silently "
                        + "never reading (dev restarts hit BUSYGROUP every boot)")
                .isTrue();
    }

    // ---------------------------------------------------------------- inbox permissions

    @Test
    void offerInboxIsReadableOnlyByItsRiderOrAnAdmin() throws Exception {
        Scenario s = scenario();
        JsonNode owner = riderAt(s.lat(), s.lng(), 2);
        JsonNode stranger = riderAt(s.lat() + 0.01, s.lng() + 0.01, 2);
        String ownerToken = owner.get("token").asText();

        mockMvc.perform(get("/api/riders/" + owner.get("id").asText() + "/offers")
                        .header("Authorization", bearer(stranger.get("token").asText())))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/riders/" + owner.get("id").asText() + "/offers")
                        .header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/riders/" + owner.get("id").asText() + "/offers"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/riders/" + owner.get("id").asText() + "/offers")
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk());
    }
}
