package com.tomato.eval;

import com.tomato.admin.ActorProvisioningService;
import com.tomato.admin.ActorProvisioningService.ProvisionedActor;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bulk provisioning for the evaluation harness. Creates the requested actors in
 * one transaction (all-or-nothing) through {@link ActorProvisioningService},
 * so eval actors follow exactly the same persistence and token rules as the
 * admin API. Emails are generated per call — the endpoint is unauthenticated by
 * design (the evaluator holds no admin credentials), so it must never collide
 * with or overwrite existing accounts.
 */
@Service
public class EvalActorsService {

    /** One rider: the evaluator needs its id, a ready-to-use token and capacity. */
    public record EvalRider(UUID id, String token, int capacity) {}

    /** One restaurant or customer: id plus a ready-to-use token. */
    public record EvalActor(UUID id, String token) {}

    /** Exact response contract from the brief — no extra fields. */
    public record EvalActorsResponse(List<EvalRider> riders,
                                     List<EvalActor> restaurants,
                                     List<EvalActor> customers) {}

    private final ActorProvisioningService provisioning;

    public EvalActorsService(ActorProvisioningService provisioning) {
        this.provisioning = provisioning;
    }

    @Transactional
    public EvalActorsResponse provision(int riderCount, int restaurantCount, int customerCount,
                                        double nearLat, double nearLng, int riderCapacity) {
        List<EvalRider> riders = new ArrayList<>(riderCount);
        for (int i = 0; i < riderCount; i++) {
            ProvisionedActor actor = provisioning.provisionRider(
                    freshEmail("rider"), freshPassword(), "Eval Rider " + (i + 1),
                    "Eval Rider " + (i + 1), riderCapacity);
            riders.add(new EvalRider(actor.id(), actor.token(), riderCapacity));
        }

        List<EvalActor> restaurants = new ArrayList<>(restaurantCount);
        for (int i = 0; i < restaurantCount; i++) {
            ProvisionedActor actor = provisioning.provisionRestaurant(
                    freshEmail("resto"), freshPassword(), "Eval Owner " + (i + 1),
                    "Eval Restaurant " + (i + 1), (i + 1) + " Eval Street",
                    nearLat, nearLng);
            restaurants.add(new EvalActor(actor.id(), actor.token()));
        }

        List<EvalActor> customers = new ArrayList<>(customerCount);
        for (int i = 0; i < customerCount; i++) {
            ProvisionedActor actor = provisioning.provisionCustomer(
                    freshEmail("cust"), freshPassword(), "Eval Customer " + (i + 1),
                    nearLat, nearLng);
            customers.add(new EvalActor(actor.id(), actor.token()));
        }

        return new EvalActorsResponse(List.copyOf(riders), List.copyOf(restaurants),
                List.copyOf(customers));
    }

    /** Globally unique: the endpoint may be called repeatedly across runs. */
    private static String freshEmail(String role) {
        return "eval-" + role + "-" + UUID.randomUUID() + "@eval.tomato.test";
    }

    /**
     * Random per-actor password. The evaluator authenticates with the returned
     * token; the password exists only because the shared provisioning path
     * requires one, and random bytes keep the accounts non-guessable.
     */
    private static String freshPassword() {
        return UUID.randomUUID().toString() + UUID.randomUUID();
    }
}
