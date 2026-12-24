package com.tomato.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.JwtAuthFilter;
import com.tomato.common.ApiException;
import com.tomato.common.security.Role;
import com.tomato.rider.Rider;
import com.tomato.rider.RiderRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Rider-facing dispatch endpoints: the offer inbox and the accept/reject answers.
 */
@RestController
@Tag(name = "Dispatch", description = "Rider offers: inbox, accept, reject")
@SecurityRequirement(name = "bearerAuth")
public class DispatchController {

    private final DispatchService dispatchService;
    private final RiderRepository riderRepository;

    public DispatchController(DispatchService dispatchService,
                              RiderRepository riderRepository) {
        this.dispatchService = dispatchService;
        this.riderRepository = riderRepository;
    }

    /**
     * Brief contract for {@code GET /api/riders/:id/offers}: an object wrapping
     * the active offers with exactly {@code offer_id} and {@code order_id}.
     * Accept/reject responses keep the richer {@link OfferView}.
     */
    public record OfferInboxItem(@JsonProperty("offer_id") String offerId,
                                 @JsonProperty("order_id") String orderId) {}

    public record OfferInbox(List<OfferInboxItem> offers) {}

    @GetMapping("/api/riders/{id}/offers")
    @Transactional(readOnly = true)
    @Operation(summary = "Live offers waiting on this rider (self or admin)")
    public OfferInbox riderOffers(@PathVariable UUID id) {
        requireRiderExists(id);
        AuthPrincipal principal = JwtAuthFilter.principal();
        if (principal.role() != Role.ADMIN) {
            JwtAuthFilter.requireRole(principal, Role.RIDER);
            Rider rider = requireRiderProfile(principal);
            if (!rider.getId().equals(id)) {
                throw ApiException.forbidden("Riders can only read their own offers");
            }
        }
        return new OfferInbox(dispatchService.activeOffers(id).stream()
                .map(view -> new OfferInboxItem(view.offerId(), view.orderId()))
                .toList());
    }

    @PostMapping("/api/dispatch/offers/{offerId}/accept")
    @Operation(summary = "Accept an offer: assigns the order to the caller rider")
    public OfferView accept(@PathVariable Long offerId) {
        return dispatchService.accept(offerId, callerRiderId());
    }

    @PostMapping("/api/dispatch/offers/{offerId}/reject")
    @Operation(summary = "Decline an offer: the order goes back into dispatch")
    public OfferView reject(@PathVariable Long offerId) {
        return dispatchService.reject(offerId, callerRiderId());
    }

    private UUID callerRiderId() {
        AuthPrincipal principal = JwtAuthFilter.principal();
        JwtAuthFilter.requireRole(principal, Role.RIDER);
        return requireRiderProfile(principal).getId();
    }

    private Rider requireRiderProfile(AuthPrincipal principal) {
        return riderRepository.findByUserId(principal.userId())
                .orElseThrow(() -> ApiException.forbidden("Rider profile not found"));
    }

    private void requireRiderExists(UUID riderId) {
        riderRepository.findById(riderId)
                .orElseThrow(() -> ApiException.notFound("Rider not found"));
    }
}
