package com.tomato.dispatch;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import com.tomato.eta.EtaService;
import com.tomato.order.Order;
import com.tomato.order.OrderEvent;
import com.tomato.order.OrderEventRepository;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.restaurant.Restaurant;
import com.tomato.rider.Rider;
import com.tomato.rider.RiderRepository;
import com.tomato.rider.RiderSearchService;
import com.tomato.tracking.TrackingEvents;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Dispatch decision logic: which rider gets an offer for a ready order, and what
 * happens when the rider answers.
 *
 * <p>Every mutating entry point runs under the order row lock, acquired before any
 * offer or rider row. That single lock order (order → offer → rider) serializes the
 * worker, the accept/reject endpoints, expiry and cancellation against each other,
 * which is what makes "exactly one winner" true under concurrency.
 */
@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

    private final OrderRepository orderRepository;
    private final OrderEventRepository eventRepository;
    private final RiderOfferRepository offerRepository;
    private final RiderRepository riderRepository;
    private final RiderSearchService riderSearch;
    private final OutboxWriter outboxWriter;
    private final DispatchOutboxRepository outboxRepository;
    private final EtaService etaService;
    private final AppProperties properties;
    private final ApplicationEventPublisher publisher;

    public DispatchService(OrderRepository orderRepository,
                           OrderEventRepository eventRepository,
                           RiderOfferRepository offerRepository,
                           RiderRepository riderRepository,
                           RiderSearchService riderSearch, OutboxWriter outboxWriter,
                           DispatchOutboxRepository outboxRepository,
                           EtaService etaService, AppProperties properties,
                           ApplicationEventPublisher publisher) {
        this.orderRepository = orderRepository;
        this.eventRepository = eventRepository;
        this.offerRepository = offerRepository;
        this.riderRepository = riderRepository;
        this.riderSearch = riderSearch;
        this.outboxWriter = outboxWriter;
        this.outboxRepository = outboxRepository;
        this.etaService = etaService;
        this.properties = properties;
        this.publisher = publisher;
    }

    // ---------------------------------------------------------------- dispatch

    /**
     * Creates the next rider offer for a READY order. Idempotent: duplicate stream
     * deliveries, concurrent workers, and orders that already have a rider or a
     * live offer all collapse to a no-op, because the checks run under the order
     * row lock. The no-rider retry, DISPATCH_STARTED, and DISPATCH_FAILED writes
     * are guarded the same way — an unconditional retry append would double every
     * round under at-least-once delivery and grow into an exponential storm that
     * starves fresh orders of the dispatch stream.
     *
     * @param attempt zero-based dispatch round; the caller gives up and records
     *                DISPATCH_FAILED once it reaches {@code no-rider-max-attempts}
     */
    @Transactional
    public void dispatchReadyOrder(UUID orderId, int attempt) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new IllegalStateException(
                        "dispatch target order no longer exists: " + orderId));
        if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            return; // stale event: the order moved on or already has a rider
        }
        if (offerRepository.findByOrderIdAndStatus(orderId, RiderOffer.Status.PENDING)
                .isPresent()) {
            return; // a live offer is already out (duplicate delivery)
        }
        if (attempt >= properties.dispatch().noRiderMaxAttempts()) {
            if (!eventRepository.existsByOrderIdAndEventType(orderId,
                    OrderEvent.Type.DISPATCH_FAILED)) {
                eventRepository.save(new OrderEvent(orderId, OrderEvent.Type.DISPATCH_FAILED,
                        null, null, "SYSTEM", null,
                        "Gave up after " + attempt + " dispatch rounds without a rider"));
                log.warn("dispatch gave up on order {} after {} rounds", orderId, attempt);
            }
            return;
        }
        if (attempt == 0 && !eventRepository.existsByOrderIdAndEventType(orderId,
                OrderEvent.Type.DISPATCH_STARTED)) {
            eventRepository.save(new OrderEvent(orderId, OrderEvent.Type.DISPATCH_STARTED, null,
                    null, "SYSTEM", null, "Dispatch started"));
        }

        Restaurant restaurant = order.getRestaurant();
        List<RiderSearchService.NearbyRider> candidates = riderSearch.findNearby(
                restaurant.getLat(), restaurant.getLng(),
                properties.rider().defaultRadiusMeters());
        if (candidates.isEmpty()) {
            // Nobody available now: schedule the next round after the configured
            // backoff instead of blocking the worker on a retry loop. The round is
            // queued at most once: outbox rows are never deleted, so an existing
            // row for this round means a duplicate delivery already scheduled it.
            // (Runs under the order row lock, so concurrent deliveries serialize
            // and cannot both pass this check.)
            if (outboxRepository.existsDispatchAttempt(orderId,
                    DispatchTypes.ORDER_READY_FOR_DISPATCH, attempt + 1)) {
                return;
            }
            outboxWriter.append(DispatchTypes.ORDER_READY_FOR_DISPATCH, orderId,
                    DispatchPayloads.readyForDispatch(orderId, attempt + 1),
                    Instant.now().plusMillis(properties.dispatch().noRiderRetryMs()));
            log.info("no riders near restaurant for order {} — round {} scheduled",
                    orderId, attempt + 1);
            return;
        }

        RiderSearchService.NearbyRider nearest = candidates.get(0);
        RiderOffer offer = new RiderOffer(orderId, nearest.riderId(), attempt + 1,
                Instant.now().plusSeconds(properties.dispatch().offerTtlSeconds()));
        offerRepository.save(offer);
        eventRepository.save(new OrderEvent(orderId, OrderEvent.Type.OFFER_CREATED, null, null,
                "SYSTEM", null,
                "Offer " + offer.getId() + " sent to rider " + nearest.riderId()
                        + " (round " + (attempt + 1) + ")"));
    }

    // ---------------------------------------------------------------- rider answers

    @Transactional
    public OfferView accept(Long offerId, UUID riderId) {
        Locked locked = lockForAnswer(offerId, riderId);
        RiderOffer offer = locked.offer();
        Order order = locked.order();
        Instant now = Instant.now();

        if (offer.getStatus() != RiderOffer.Status.PENDING) {
            throw ApiException.conflict(
                    "Offer is no longer pending (status: " + offer.getStatus() + ")");
        }
        if (offer.isExpiredAt(now)) {
            // The expiry sweep owns the PENDING → EXPIRED write; refusing here keeps
            // the transition single-writer.
            throw ApiException.conflict("Offer has expired");
        }
        if (order.getStatus() != OrderStatus.READY) {
            throw ApiException.conflict("Order is no longer awaiting pickup");
        }
        if (order.getAssignedRiderId() != null) {
            throw ApiException.conflict("Order already has an assigned rider");
        }
        Rider rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> ApiException.notFound("Rider not found"));
        if (!rider.hasCapacity()) {
            throw ApiException.conflict("Rider is at capacity");
        }

        rider.incrementLoad();
        order.assignRider(riderId);
        offer.accept(now);
        eventRepository.save(new OrderEvent(order.getId(), OrderEvent.Type.RIDER_ASSIGNED,
                null, null, "RIDER", riderId,
                "Rider " + rider.getName() + " accepted offer " + offer.getId()));
        // Assignment adds the rider → restaurant leg; recompute inside this transaction
        // so the committed order row already carries the pickup-phase ETA.
        etaService.refresh(order);
        publisher.publishEvent(new TrackingEvents.RiderAssigned(order.getId(), riderId,
                order.getEtaSeconds(), order.getEtaDistanceMeters(), now));
        return toView(offer, now);
    }

    @Transactional
    public OfferView reject(Long offerId, UUID riderId) {
        Locked locked = lockForAnswer(offerId, riderId);
        RiderOffer offer = locked.offer();
        Order order = locked.order();
        Instant now = Instant.now();

        if (offer.getStatus() != RiderOffer.Status.PENDING) {
            throw ApiException.conflict(
                    "Offer is no longer pending (status: " + offer.getStatus() + ")");
        }
        if (offer.isExpiredAt(now)) {
            throw ApiException.conflict("Offer has expired");
        }
        offer.reject(now);
        eventRepository.save(new OrderEvent(order.getId(), OrderEvent.Type.OFFER_REJECTED,
                null, null, "RIDER", riderId,
                "Rider declined offer " + offer.getId()));
        // Straight back into the queue for the next nearest rider; carrying the
        // attempt counter over keeps repeated rejections inside the round limit.
        outboxWriter.append(DispatchTypes.ORDER_READY_FOR_DISPATCH, order.getId(),
                DispatchPayloads.readyForDispatch(order.getId(), offer.getAttempt()), now);
        return toView(offer, now);
    }

    /** Live (pending and not yet past expiry) offers for one rider. */
    @Transactional(readOnly = true)
    public List<OfferView> activeOffers(UUID riderId) {
        Instant now = Instant.now();
        return offerRepository
                .findByRiderIdAndStatusOrderByCreatedAtDesc(riderId, RiderOffer.Status.PENDING)
                .stream()
                .filter(offer -> !offer.isExpiredAt(now)) // sweep has not caught up yet
                .map(offer -> toView(offer, now))
                .toList();
    }

    // ---------------------------------------------------------------- internals

    private record Locked(RiderOffer offer, Order order) {}

    /**
     * Locks an offer together with its order. The order row is always locked
     * before the offer row (matching {@code OrderService.transition}), so a rider
     * answering at the same moment an order is cancelled serializes instead of
     * deadlocking.
     */
    private Locked lockForAnswer(Long offerId, UUID riderId) {
        RiderOffer offer = offerRepository.findById(offerId)
                .orElseThrow(() -> ApiException.notFound("Offer not found"));
        if (!offer.getRiderId().equals(riderId)) {
            // Do not reveal the existence of other riders' offers.
            throw ApiException.notFound("Offer not found");
        }
        Order order = orderRepository.findByIdForUpdate(offer.getOrderId())
                .orElseThrow(() -> ApiException.notFound("Order not found"));
        RiderOffer locked = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> ApiException.notFound("Offer not found"));
        return new Locked(locked, order);
    }

    private static OfferView toView(RiderOffer offer, Instant now) {
        return new OfferView(
                String.valueOf(offer.getId()),
                offer.getOrderId().toString(),
                offer.getRiderId().toString(),
                offer.getStatus().name(),
                offer.getAttempt(),
                offer.getCreatedAt(),
                offer.getExpiresAt(),
                Duration.between(now, offer.getExpiresAt()).getSeconds());
    }
}
