package com.tomato.admin;

import com.tomato.auth.UserRepository;
import com.tomato.customer.CustomerRepository;
import com.tomato.rider.Rider;
import com.tomato.rider.RiderRepository;
import com.tomato.restaurant.RestaurantRepository;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    public record ActorSummary(String id, String role, String email, String displayName,
                               String detail) {}

    private final ActorProvisioningService provisioning;
    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;

    public AdminController(ActorProvisioningService provisioning, UserRepository userRepository,
                           CustomerRepository customerRepository,
                           RestaurantRepository restaurantRepository,
                           RiderRepository riderRepository) {
        this.provisioning = provisioning;
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
    }

    @PostMapping("/restaurants")
    public ActorProvisioningService.ProvisionedActor createRestaurant(
            @Valid @RequestBody AdminRequests.CreateRestaurantRequest request) {
        return provisioning.provisionRestaurant(request.email(), request.password(),
                request.displayName(), request.name(), request.address(),
                request.lat(), request.lng());
    }

    @PostMapping("/riders")
    public ActorProvisioningService.ProvisionedActor createRider(
            @Valid @RequestBody AdminRequests.CreateRiderRequest request) {
        return provisioning.provisionRider(request.email(), request.password(),
                request.displayName(), request.name(), request.capacity());
    }

    @GetMapping("/actors")
    public List<ActorSummary> listActors() {
        var users = userRepository.findAll();
        return users.stream().map(user -> {
            String detail = switch (user.getRole()) {
                case RIDER -> riderRepository.findByUserId(user.getId())
                        .map(r -> r.getName() + " (capacity " + r.getCapacity() + ", "
                                + r.getStatus() + ")")
                        .orElse("");
                case RESTAURANT -> restaurantRepository.findByUserId(user.getId())
                        .map(r -> r.getName() + " (" + r.getStatus() + ")")
                        .orElse("");
                case CUSTOMER -> customerRepository.findByUserId(user.getId())
                        .map(c -> "customer " + c.getId())
                        .orElse("");
                case ADMIN -> "administrator";
            };
            return new ActorSummary(user.getId().toString(), user.getRole().name(),
                    user.getEmail(), user.getDisplayName(), detail);
        }).toList();
    }

    @GetMapping("/riders")
    public List<RiderView> listRiders() {
        return riderRepository.findAll().stream()
                .map(RiderView::from)
                .toList();
    }

    public record RiderView(String id, String name, int capacity, int activeLoad, String status,
                            Double lastLat, Double lastLng) {
        static RiderView from(Rider rider) {
            return new RiderView(rider.getId().toString(), rider.getName(), rider.getCapacity(),
                    rider.getActiveLoad(), rider.getStatus().name(), rider.getLastLat(),
                    rider.getLastLng());
        }
    }
}
