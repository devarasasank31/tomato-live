package com.tomato.admin;

import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.JwtService;
import com.tomato.auth.User;
import com.tomato.auth.UserRepository;
import com.tomato.common.ApiException;
import com.tomato.common.security.Role;
import com.tomato.customer.Customer;
import com.tomato.customer.CustomerRepository;
import com.tomato.restaurant.Restaurant;
import com.tomato.restaurant.RestaurantRepository;
import com.tomato.rider.Rider;
import com.tomato.rider.RiderRepository;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Controlled provisioning of platform actors. Used by the admin API and (when enabled) by the
 * evaluation actor endpoint so both paths share identical rules.
 */
@Service
public class ActorProvisioningService {

    public record ProvisionedActor(UUID id, UUID userId, String email, String displayName,
                                   String token) {}

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public ActorProvisioningService(UserRepository userRepository,
                                    CustomerRepository customerRepository,
                                    RestaurantRepository restaurantRepository,
                                    RiderRepository riderRepository,
                                    PasswordEncoder passwordEncoder,
                                    JwtService jwtService) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public ProvisionedActor provisionCustomer(String email, String password, String displayName,
                                              Double defaultLat, Double defaultLng) {
        User user = createUser(email, password, displayName, Role.CUSTOMER);
        Customer customer = customerRepository.save(
                new Customer(user.getId(), defaultLat, defaultLng));
        return toActor(customer.getId(), user);
    }

    @Transactional
    public ProvisionedActor provisionRestaurant(String email, String password, String displayName,
                                                String name, String address, double lat, double lng) {
        User user = createUser(email, password, displayName, Role.RESTAURANT);
        Restaurant restaurant = restaurantRepository.save(
                new Restaurant(user.getId(), name, address, lat, lng));
        return toActor(restaurant.getId(), user);
    }

    @Transactional
    public ProvisionedActor provisionRider(String email, String password, String displayName,
                                           String name, int capacity) {
        User user = createUser(email, password, displayName, Role.RIDER);
        Rider rider = riderRepository.save(new Rider(user.getId(), name, capacity));
        return toActor(rider.getId(), user);
    }

    private User createUser(String email, String password, String displayName, Role role) {
        String normalized = email.trim().toLowerCase();
        if (userRepository.existsByEmail(normalized)) {
            throw ApiException.conflict("An account with this email already exists");
        }
        return userRepository.save(new User(normalized, passwordEncoder.encode(password),
                role, displayName.trim()));
    }

    private ProvisionedActor toActor(UUID id, User user) {
        String token = jwtService.issueToken(
                new AuthPrincipal(user.getId(), user.getEmail(), user.getRole(), null));
        return new ProvisionedActor(id, user.getId(), user.getEmail(), user.getDisplayName(), token);
    }
}
