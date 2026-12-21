package com.tomato.customer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "customers")
public class Customer {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, unique = true)
    private UUID userId;

    @Column(name = "default_lat")
    private Double defaultLat;

    @Column(name = "default_lng")
    private Double defaultLng;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected Customer() {}

    public Customer(UUID userId, Double defaultLat, Double defaultLng) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.defaultLat = defaultLat;
        this.defaultLng = defaultLng;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public Double getDefaultLat() {
        return defaultLat;
    }

    public Double getDefaultLng() {
        return defaultLng;
    }
}
