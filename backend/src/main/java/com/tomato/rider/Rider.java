package com.tomato.rider;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "riders")
public class Rider {

    public enum Status { ONLINE, OFFLINE }

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, unique = true)
    private UUID userId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_load", nullable = false)
    private int activeLoad;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.OFFLINE;

    @Column(name = "last_lat")
    private Double lastLat;

    @Column(name = "last_lng")
    private Double lastLng;

    @Column(name = "last_location_at")
    private Instant lastLocationAt;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected Rider() {}

    public Rider(UUID userId, String name, int capacity) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.name = name;
        this.capacity = capacity;
    }

    /** True when the rider can accept another order right now. */
    public boolean hasCapacity() {
        return activeLoad < capacity;
    }

    public void applyLocation(double lat, double lng, Instant at) {
        this.lastLat = lat;
        this.lastLng = lng;
        this.lastLocationAt = at;
        this.lastSeenAt = at;
        this.status = Status.ONLINE;
        this.updatedAt = Instant.now();
    }

    public void markOffline(Instant at) {
        this.status = Status.OFFLINE;
        this.lastSeenAt = at;
        this.updatedAt = Instant.now();
    }

    public void incrementLoad() {
        this.activeLoad++;
        this.updatedAt = Instant.now();
    }

    public void decrementLoad() {
        if (activeLoad > 0) {
            activeLoad--;
        }
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getName() {
        return name;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getActiveLoad() {
        return activeLoad;
    }

    public Status getStatus() {
        return status;
    }

    public Double getLastLat() {
        return lastLat;
    }

    public Double getLastLng() {
        return lastLng;
    }

    public Instant getLastLocationAt() {
        return lastLocationAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }
}
