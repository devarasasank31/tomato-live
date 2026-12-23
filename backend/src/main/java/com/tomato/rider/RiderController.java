package com.tomato.rider;

import com.tomato.auth.JwtAuthFilter;
import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.common.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider location and availability")
@SecurityRequirement(name = "bearerAuth")
public class RiderController {

    public record LocationRequest(
            @NotNull @Min(-90) @Max(90) Double lat,
            @NotNull @Min(-180) @Max(180) Double lng) {}

    public record LocationView(double lat, double lng, Instant recordedAt, boolean online,
                               boolean persistedToDatabase) {}

    public record RiderView(String id, String name, int capacity, int activeLoad, String status,
                            Double lastLat, Double lastLng, Instant lastLocationAt) {}

    private final RiderRepository riderRepository;
    private final RiderLocationService locationService;
    private final RiderSearchService searchService;

    public RiderController(RiderRepository riderRepository, RiderLocationService locationService,
                           RiderSearchService searchService) {
        this.riderRepository = riderRepository;
        this.locationService = locationService;
        this.searchService = searchService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Publish the caller rider's live location")
    public LocationView publishLocation(@PathVariable UUID id,
                                        @Valid @RequestBody LocationRequest request) {
        requireSelfOrAdmin(id);
        RiderLocationService.LocationPing ping =
                locationService.record(id, request.lat(), request.lng());
        return new LocationView(ping.lat(), ping.lng(), ping.recordedAt(), true,
                ping.persistedToDatabase());
    }

    @GetMapping("/{id}/location")
    @Transactional(readOnly = true)
    @Operation(summary = "Latest known location of a rider")
    public LocationView getLocation(@PathVariable UUID id) {
        requireSelfOrAdmin(id);
        Rider rider = riderRepository.findById(id)
                .orElseThrow(() -> ApiException.notFound("Rider not found"));
        boolean online = locationService.isPresent(id);
        if (rider.getLastLat() == null || rider.getLastLng() == null) {
            throw ApiException.notFound("Rider has not reported a location yet");
        }
        return new LocationView(rider.getLastLat(), rider.getLastLng(),
                rider.getLastLocationAt(), online, true);
    }

    @GetMapping("/nearby")
    @Transactional(readOnly = true)
    @Operation(summary = "Nearest online riders with spare capacity")
    public List<RiderSearchService.NearbyRider> nearby(
            @RequestParam double lat,
            @RequestParam double lng,
            @RequestParam(defaultValue = "${tomato.rider.default-radius-meters}") long radiusMeters) {
        JwtAuthFilter.requireRole(JwtAuthFilter.principal(), Role.ADMIN);
        return searchService.findNearby(lat, lng, radiusMeters);
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    @Operation(summary = "Rider profile with load and availability")
    public RiderView getRider(@PathVariable UUID id) {
        JwtAuthFilter.requireRole(JwtAuthFilter.principal(), Role.ADMIN);
        Rider rider = riderRepository.findById(id)
                .orElseThrow(() -> ApiException.notFound("Rider not found"));
        String status = locationService.isPresent(id) ? "ONLINE" : "OFFLINE";
        return new RiderView(rider.getId().toString(), rider.getName(), rider.getCapacity(),
                rider.getActiveLoad(), status, rider.getLastLat(), rider.getLastLng(),
                rider.getLastLocationAt());
    }

    @PostMapping("/{id}/offline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Take the caller rider offline immediately")
    public void goOffline(@PathVariable UUID id) {
        requireSelfOrAdmin(id);
        locationService.markOffline(id);
    }

    /**
     * A rider may only touch their own location; admins may act on any rider (used by the
     * operations dashboard to simulate pings). The rider row must exist in either case.
     */
    private void requireSelfOrAdmin(UUID riderId) {
        AuthPrincipal principal = JwtAuthFilter.principal();
        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() -> ApiException.notFound("Rider not found"));
        if (principal.role() == Role.ADMIN) {
            return;
        }
        JwtAuthFilter.requireRole(principal, Role.RIDER);
        if (!rider.getUserId().equals(principal.userId())) {
            throw ApiException.forbidden("Riders can only update their own location");
        }
    }
}
