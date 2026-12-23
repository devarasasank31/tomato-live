package com.tomato.order;

import com.tomato.restaurant.Restaurant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "customer_id")
    private com.tomato.customer.Customer customer;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "restaurant_id")
    private Restaurant restaurant;

    @Column(name = "assigned_rider_id")
    private UUID assignedRiderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrderStatus status = OrderStatus.PLACED;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false)
    private PaymentStatus paymentStatus = PaymentStatus.PENDING;

    @Column(nullable = false)
    private String currency = "INR";

    @Column(name = "subtotal_cents", nullable = false)
    private long subtotalCents;

    @Column(name = "delivery_fee_cents", nullable = false)
    private long deliveryFeeCents;

    @Column(name = "total_cents", nullable = false)
    private long totalCents;

    @Column(name = "destination_lat", nullable = false)
    private double destinationLat;

    @Column(name = "destination_lng", nullable = false)
    private double destinationLng;

    @Column(name = "destination_address", nullable = false)
    private String destinationAddress;

    @Column(name = "eta_seconds")
    private Integer etaSeconds;

    @Column(name = "eta_distance_meters")
    private Long etaDistanceMeters;

    @Column(name = "eta_updated_at")
    private Instant etaUpdatedAt;

    @Column(name = "cancel_reason")
    private String cancelReason;

    @Version
    @Column(nullable = false)
    private Long version;

    @OneToMany(mappedBy = "order", cascade = jakarta.persistence.CascadeType.ALL,
            orphanRemoval = true)
    private List<OrderItem> items = new ArrayList<>();

    @Column(name = "placed_at", nullable = false)
    private Instant placedAt = Instant.now();

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "ready_at")
    private Instant readyAt;

    @Column(name = "picked_up_at")
    private Instant pickedUpAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected Order() {}

    public Order(com.tomato.customer.Customer customer, Restaurant restaurant,
                 String currency, long subtotalCents, long deliveryFeeCents,
                 double destinationLat, double destinationLng, String destinationAddress) {
        this.id = UUID.randomUUID();
        this.customer = customer;
        this.restaurant = restaurant;
        this.currency = currency;
        this.subtotalCents = subtotalCents;
        this.deliveryFeeCents = deliveryFeeCents;
        this.totalCents = subtotalCents + deliveryFeeCents;
        this.destinationLat = destinationLat;
        this.destinationLng = destinationLng;
        this.destinationAddress = destinationAddress;
    }

    public void addItem(OrderItem item) {
        item.setOrder(this);
        items.add(item);
    }

    /** Applies a validated transition and stamps the corresponding lifecycle time. */
    public void transitionTo(OrderStatus target, String cancelReason) {
        this.status = target;
        Instant now = Instant.now();
        switch (target) {
            case ACCEPTED -> this.acceptedAt = now;
            case READY -> this.readyAt = now;
            case PICKED_UP -> this.pickedUpAt = now;
            case DELIVERED -> this.deliveredAt = now;
            case CANCELLED -> {
                this.cancelledAt = now;
                this.cancelReason = cancelReason;
            }
            default -> { }
        }
        this.updatedAt = now;
    }

    public void markPaid() {
        this.paymentStatus = PaymentStatus.PAID;
        this.updatedAt = Instant.now();
    }

    public void markPaymentFailed() {
        this.paymentStatus = PaymentStatus.FAILED;
        this.updatedAt = Instant.now();
    }

    public void assignRider(UUID riderId) {
        this.assignedRiderId = riderId;
        this.updatedAt = Instant.now();
    }

    public void updateEta(Integer etaSeconds, Long etaDistanceMeters) {
        this.etaSeconds = etaSeconds;
        this.etaDistanceMeters = etaDistanceMeters;
        this.etaUpdatedAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public com.tomato.customer.Customer getCustomer() {
        return customer;
    }

    public Restaurant getRestaurant() {
        return restaurant;
    }

    public UUID getAssignedRiderId() {
        return assignedRiderId;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public PaymentStatus getPaymentStatus() {
        return paymentStatus;
    }

    public String getCurrency() {
        return currency;
    }

    public long getSubtotalCents() {
        return subtotalCents;
    }

    public long getDeliveryFeeCents() {
        return deliveryFeeCents;
    }

    public long getTotalCents() {
        return totalCents;
    }

    public double getDestinationLat() {
        return destinationLat;
    }

    public double getDestinationLng() {
        return destinationLng;
    }

    public String getDestinationAddress() {
        return destinationAddress;
    }

    public Integer getEtaSeconds() {
        return etaSeconds;
    }

    public Long getEtaDistanceMeters() {
        return etaDistanceMeters;
    }

    public Instant getEtaUpdatedAt() {
        return etaUpdatedAt;
    }

    public String getCancelReason() {
        return cancelReason;
    }

    public List<OrderItem> getItems() {
        return items;
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public Instant getAcceptedAt() {
        return acceptedAt;
    }

    public Instant getReadyAt() {
        return readyAt;
    }

    public Instant getPickedUpAt() {
        return pickedUpAt;
    }

    public Instant getDeliveredAt() {
        return deliveredAt;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }
}
