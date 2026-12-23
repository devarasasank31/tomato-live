package com.tomato.order;

import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import com.tomato.customer.Customer;
import com.tomato.customer.CustomerRepository;
import com.tomato.dispatch.DispatchPayloads;
import com.tomato.dispatch.DispatchTypes;
import com.tomato.dispatch.OutboxWriter;
import com.tomato.dispatch.RiderOffer;
import com.tomato.dispatch.RiderOfferRepository;
import com.tomato.eta.EtaService;
import com.tomato.order.OrderViews.DestinationView;
import com.tomato.order.OrderViews.EventView;
import com.tomato.order.OrderViews.ItemView;
import com.tomato.order.OrderViews.OrderView;
import com.tomato.payment.Payment;
import com.tomato.payment.PaymentRepository;
import com.tomato.restaurant.MenuItem;
import com.tomato.restaurant.MenuItemRepository;
import com.tomato.restaurant.Restaurant;
import com.tomato.restaurant.RestaurantRepository;
import com.tomato.rider.RiderRepository;
import com.tomato.tracking.TrackingEvents;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {

    private static final int MAX_QUANTITY_PER_ITEM = 20;

    private final OrderRepository orderRepository;
    private final OrderEventRepository eventRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final MenuItemRepository menuItemRepository;
    private final RiderRepository riderRepository;
    private final IdempotencyRecordRepository idempotencyRepository;
    private final PaymentRepository paymentRepository;
    private final OutboxWriter outboxWriter;
    private final RiderOfferRepository riderOfferRepository;
    private final EtaService etaService;
    private final AppProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher publisher;

    public OrderService(OrderRepository orderRepository, OrderEventRepository eventRepository,
                        CustomerRepository customerRepository,
                        RestaurantRepository restaurantRepository,
                        MenuItemRepository menuItemRepository, RiderRepository riderRepository,
                        IdempotencyRecordRepository idempotencyRepository,
                        PaymentRepository paymentRepository, OutboxWriter outboxWriter,
                        RiderOfferRepository riderOfferRepository, EtaService etaService,
                        AppProperties properties,
                        PlatformTransactionManager transactionManager,
                        ApplicationEventPublisher publisher) {
        this.orderRepository = orderRepository;
        this.eventRepository = eventRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.menuItemRepository = menuItemRepository;
        this.riderRepository = riderRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.paymentRepository = paymentRepository;
        this.outboxWriter = outboxWriter;
        this.riderOfferRepository = riderOfferRepository;
        this.etaService = etaService;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.publisher = publisher;
    }

    // ---------------------------------------------------------------- creation

    /**
     * Creates an order. When an Idempotency-Key is supplied, repeated calls with the same payload
     * return the original order instead of creating another one; a key reused with a different
     * payload is rejected with 409.
     */
    public OrderView create(AuthPrincipal principal, OrderDtos.CreateOrderRequest request,
                            String idempotencyKey) {
        requireCustomer(principal);
        String key = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();
        if (key != null && key.length() > 128) {
            throw ApiException.badRequest("Idempotency-Key must be at most 128 characters");
        }
        String requestHash = requestHash(request);

        if (key != null) {
            UUID existingOrderId = findExistingOrderId(key, requestHash);
            if (existingOrderId != null) {
                return viewOf(existingOrderId);
            }
        }

        try {
            return transactionTemplate.execute(status ->
                    doCreate(principal, request, key, requestHash));
        } catch (DataIntegrityViolationException ex) {
            // A concurrent request with the same key won the race; return its order.
            if (key != null) {
                UUID existingOrderId = findExistingOrderId(key, requestHash);
                if (existingOrderId != null) {
                    return viewOf(existingOrderId);
                }
            }
            throw ex;
        }
    }

    private UUID findExistingOrderId(String key, String requestHash) {
        return idempotencyRepository.findById(key).map(record -> {
            if (!record.getRequestHash().equals(requestHash)) {
                throw ApiException.conflict(
                        "Idempotency-Key was already used with a different request payload");
            }
            return record.getOrderId();
        }).orElse(null);
    }

    /** Builds a view inside a transaction so lazy associations can be initialized. */
    private OrderView viewOf(UUID orderId) {
        return transactionTemplate.execute(status -> {
            Order order = orderRepository.findById(orderId)
                    .orElseThrow(() -> ApiException.conflict(
                            "Idempotency-Key points to an order that no longer exists"));
            return toView(order, eventRepository.findByOrderIdOrderByOccurredAtAsc(orderId));
        });
    }

    private OrderView doCreate(AuthPrincipal principal, OrderDtos.CreateOrderRequest request,
                               String key, String requestHash) {
        Customer customer = customerRepository.findByUserId(principal.userId())
                .orElseThrow(() -> ApiException.forbidden("Only customers can place orders"));
        Restaurant restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> ApiException.notFound("Restaurant not found"));
        if (restaurant.getStatus() != Restaurant.Status.OPEN) {
            throw ApiException.conflict("Restaurant is not accepting orders");
        }
        validateCoordinates(request.destination().lat(), request.destination().lng());

        Map<UUID, MenuItem> menu = menuItemRepository
                .findByRestaurantIdOrderByCreatedAtAsc(restaurant.getId()).stream()
                .collect(Collectors.toMap(MenuItem::getId, m -> m, (a, b) -> a));

        // Resolve every line against the menu first so totals are computed from server-side
        // prices before anything is persisted.
        record ResolvedItem(MenuItem menuItem, int quantity) {}
        List<ResolvedItem> resolved = new java.util.ArrayList<>();
        long subtotal = 0;
        for (OrderDtos.ItemRequest item : request.items()) {
            MenuItem menuItem = menu.get(item.menuItemId());
            if (menuItem == null) {
                throw ApiException.badRequest("Menu item does not belong to this restaurant: "
                        + item.menuItemId());
            }
            if (!menuItem.isAvailable()) {
                throw ApiException.conflict("Menu item is currently unavailable: "
                        + menuItem.getName());
            }
            if (item.quantity() > MAX_QUANTITY_PER_ITEM) {
                throw ApiException.badRequest("Quantity limit exceeded for " + menuItem.getName());
            }
            resolved.add(new ResolvedItem(menuItem, item.quantity()));
            subtotal += menuItem.getPriceCents() * item.quantity();
        }
        if (subtotal <= 0) {
            throw ApiException.badRequest("Order subtotal must be positive");
        }

        Order order = new Order(customer, restaurant, "INR", subtotal,
                properties.order().deliveryFeeCents(),
                request.destination().lat(), request.destination().lng(),
                request.destination().address().trim());
        for (ResolvedItem item : resolved) {
            order.addItem(new OrderItem(item.menuItem().getName(), item.menuItem().getPriceCents(),
                    item.quantity()));
        }

        orderRepository.save(order);
        paymentRepository.save(new Payment(order.getId(), order.getTotalCents(),
                order.getCurrency()));
        eventRepository.save(new OrderEvent(order.getId(), OrderEvent.Type.PLACED, null,
                OrderStatus.PLACED, principal.role().name(), principal.userId(),
                "Order placed"));

        if (key != null) {
            // Primary key on the key makes a concurrent duplicate fail here, rolling back the
            // whole creation; the caller then returns the winning order.
            idempotencyRepository.saveAndFlush(
                    new IdempotencyRecord(key, requestHash, order.getId()));
        }
        // The customer sees the order the moment it is created, so it must already
        // carry the provisional restaurant → destination estimate.
        etaService.refresh(order);
        return toView(order, List.of());
    }

    // ---------------------------------------------------------------- reads

    @Transactional(readOnly = true)
    public OrderView get(AuthPrincipal principal, UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found"));
        assertVisible(order, principal);
        List<OrderEvent> events = eventRepository.findByOrderIdOrderByOccurredAtAsc(orderId);
        return toView(order, events);
    }

    @Transactional(readOnly = true)
    public List<OrderView> list(AuthPrincipal principal, String statusFilter) {
        List<Order> orders = switch (principal.role()) {
            case ADMIN -> {
                if (statusFilter == null || statusFilter.isBlank()) {
                    yield orderRepository.findTop100ByOrderByCreatedAtDesc();
                }
                yield orderRepository.findByStatusOrderByCreatedAtDesc(parseStatus(statusFilter));
            }
            case CUSTOMER -> {
                Customer customer = customerRepository.findByUserId(principal.userId())
                        .orElseThrow(() -> ApiException.forbidden("Customer profile not found"));
                yield orderRepository.findByCustomerIdOrderByCreatedAtDesc(customer.getId());
            }
            case RESTAURANT -> {
                Restaurant restaurant = restaurantRepository.findByUserId(principal.userId())
                        .orElseThrow(() -> ApiException.forbidden("Restaurant profile not found"));
                yield orderRepository.findByRestaurant_IdOrderByCreatedAtDesc(restaurant.getId());
            }
            case RIDER -> {
                var rider = riderRepository.findByUserId(principal.userId())
                        .orElseThrow(() -> ApiException.forbidden("Rider profile not found"));
                yield orderRepository.findByAssignedRiderIdOrderByCreatedAtDesc(rider.getId());
            }
        };
        return orders.stream().map(order -> toView(order, List.of())).toList();
    }

    // ---------------------------------------------------------------- transitions

    @Transactional
    public OrderView transition(AuthPrincipal principal, UUID orderId,
                                OrderDtos.StatusRequest request) {
        OrderStatus target = parseStatus(request.status());
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found"));

        assertCanTransition(order, principal, target);

        if (!order.getStatus().canTransitionTo(target)) {
            throw ApiException.conflict("Order cannot move from " + order.getStatus()
                    + " to " + target);
        }
        if (target == OrderStatus.ACCEPTED && order.getPaymentStatus() != PaymentStatus.PAID) {
            throw ApiException.conflict("Payment must be confirmed before acceptance");
        }
        if ((target == OrderStatus.PICKED_UP || target == OrderStatus.DELIVERED)
                && order.getAssignedRiderId() == null) {
            throw ApiException.conflict("Order has no assigned rider");
        }

        OrderStatus from = order.getStatus();
        order.transitionTo(target, request.reason());
        orderRepository.save(order);
        eventRepository.save(new OrderEvent(order.getId(), eventTypeFor(target), from, target,
                principal.role().name(), principal.userId(), request.reason()));

        afterTransition(order, target);
        return toView(order, List.of());
    }

    /**
     * Side effects that must commit atomically with the transition itself:
     * a READY order enters dispatch through the outbox, a cancellation closes the
     * live rider offer, and a terminal state releases the rider's capacity.
     * Lock order stays consistent with dispatch: order row first (already held),
     * then offer, then rider.
     */
    private void afterTransition(Order order, OrderStatus target) {
        if (target == OrderStatus.READY) {
            outboxWriter.append(DispatchTypes.ORDER_READY_FOR_DISPATCH, order.getId(),
                    DispatchPayloads.readyForDispatch(order.getId(), 0), Instant.now());
        }
        if (target == OrderStatus.CANCELLED) {
            riderOfferRepository
                    .findByOrderIdAndStatusForUpdate(order.getId(), RiderOffer.Status.PENDING)
                    .ifPresent(offer -> offer.cancel(Instant.now()));
        }
        if ((target == OrderStatus.DELIVERED || target == OrderStatus.CANCELLED)
                && order.getAssignedRiderId() != null) {
            // Capacity is held from acceptance until the order reaches a terminal
            // state; the lock prevents a concurrent acceptance racing this release.
            riderRepository.findByIdForUpdate(order.getAssignedRiderId())
                    .ifPresent(rider -> rider.decrementLoad());
        }
        // The status change alters which legs remain, so the ETA is recomputed and
        // stored inside the same transaction as the transition itself.
        etaService.refresh(order);
        // AFTER_COMMIT listeners turn this into SSE frames; publishing here keeps
        // the payload exactly as committed.
        publisher.publishEvent(new TrackingEvents.OrderStatusChanged(order.getId(), target,
                order.getAssignedRiderId(), order.getEtaSeconds(),
                order.getEtaDistanceMeters(), Instant.now()));
    }

    private void assertCanTransition(Order order, AuthPrincipal principal, OrderStatus target) {
        switch (principal.role()) {
            case ADMIN -> { }
            case RESTAURANT -> {
                requireOwnRestaurant(order, principal);
                if (target != OrderStatus.ACCEPTED && target != OrderStatus.READY
                        && target != OrderStatus.CANCELLED) {
                    throw ApiException.forbidden("Restaurants cannot set status " + target);
                }
            }
            case RIDER -> {
                requireAssignedRider(order, principal);
                if (target != OrderStatus.PICKED_UP && target != OrderStatus.DELIVERED) {
                    throw ApiException.forbidden("Riders cannot set status " + target);
                }
            }
            case CUSTOMER -> {
                if (target != OrderStatus.CANCELLED) {
                    throw ApiException.forbidden("Customers cannot set status " + target);
                }
                requireOwnOrder(order, principal);
                if (order.getStatus() != OrderStatus.PLACED) {
                    throw ApiException.conflict("Only orders that are still PLACED can be "
                            + "cancelled by the customer");
                }
            }
        }
    }

    private void assertVisible(Order order, AuthPrincipal principal) {
        switch (principal.role()) {
            case ADMIN -> { }
            case CUSTOMER -> requireOwnOrder(order, principal);
            case RESTAURANT -> requireOwnRestaurant(order, principal);
            case RIDER -> requireAssignedRider(order, principal);
        }
    }

    private void requireOwnOrder(Order order, AuthPrincipal principal) {
        if (!order.getCustomer().getUserId().equals(principal.userId())) {
            throw ApiException.forbidden("You do not have access to this order");
        }
    }

    private void requireOwnRestaurant(Order order, AuthPrincipal principal) {
        Restaurant restaurant = restaurantRepository.findByUserId(principal.userId())
                .orElseThrow(() -> ApiException.forbidden("Restaurant profile not found"));
        if (!restaurant.getId().equals(order.getRestaurant().getId())) {
            throw ApiException.forbidden("You do not have access to this order");
        }
    }

    private void requireAssignedRider(Order order, AuthPrincipal principal) {
        var rider = riderRepository.findByUserId(principal.userId())
                .orElseThrow(() -> ApiException.forbidden("Rider profile not found"));
        if (!rider.getId().equals(order.getAssignedRiderId())) {
            throw ApiException.forbidden("You do not have access to this order");
        }
    }

    // ---------------------------------------------------------------- helpers

    private void requireCustomer(AuthPrincipal principal) {
        if (principal.role() != com.tomato.common.security.Role.CUSTOMER) {
            throw ApiException.forbidden("Only customers can place orders");
        }
    }

    private static OrderStatus parseStatus(String raw) {
        try {
            return OrderStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("Unknown order status: " + raw);
        }
    }

    private static OrderEvent.Type eventTypeFor(OrderStatus target) {
        return switch (target) {
            case ACCEPTED -> OrderEvent.Type.ACCEPTED;
            case READY -> OrderEvent.Type.READY;
            case PICKED_UP -> OrderEvent.Type.PICKED_UP;
            case DELIVERED -> OrderEvent.Type.DELIVERED;
            case CANCELLED -> OrderEvent.Type.CANCELLED;
            case PLACED -> OrderEvent.Type.PLACED;
        };
    }

    private static void validateCoordinates(double lat, double lng) {
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw ApiException.badRequest("Destination coordinates are out of range");
        }
    }

    private static String requestHash(OrderDtos.CreateOrderRequest request) {
        String items = request.items().stream()
                .sorted(java.util.Comparator.comparing(OrderDtos.ItemRequest::menuItemId))
                .map(i -> i.menuItemId() + "x" + i.quantity())
                .collect(Collectors.joining(","));
        String canonical = request.restaurantId() + "|" + request.destination().lat() + "|"
                + request.destination().lng() + "|"
                + request.destination().address().trim() + "|" + items;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(
                    StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by the JVM", ex);
        }
    }

    private OrderView toView(Order order, List<OrderEvent> events) {
        List<ItemView> items = order.getItems().stream()
                .map(i -> new ItemView(i.getName(), i.getUnitPriceCents(), i.getQuantity(),
                        i.getLineTotalCents()))
                .toList();
        List<EventView> eventViews = events.stream()
                .map(e -> new EventView(e.getEventType().name(),
                        e.getFromStatus() == null ? null : e.getFromStatus().name(),
                        e.getToStatus() == null ? null : e.getToStatus().name(),
                        e.getActorRole(), e.getMessage(), e.getOccurredAt()))
                .toList();
        return new OrderView(
                order.getId().toString(),
                order.getStatus().name(),
                order.getTotalCents(),
                order.getCurrency(),
                order.getSubtotalCents(),
                order.getDeliveryFeeCents(),
                order.getPaymentStatus().name(),
                order.getRestaurant().getId().toString(),
                order.getRestaurant().getName(),
                order.getDestinationAddress(),
                order.getDestinationLat(),
                order.getDestinationLng(),
                items,
                order.getEtaSeconds(),
                order.getEtaDistanceMeters(),
                order.getAssignedRiderId() == null ? null : order.getAssignedRiderId().toString(),
                order.getCancelReason(),
                order.getPlacedAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getPickedUpAt(),
                order.getDeliveredAt(),
                order.getCancelledAt(),
                eventViews);
    }
}
