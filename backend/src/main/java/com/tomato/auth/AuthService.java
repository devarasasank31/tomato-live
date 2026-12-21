package com.tomato.auth;

import com.tomato.common.ApiException;
import com.tomato.common.security.Role;
import com.tomato.customer.Customer;
import com.tomato.customer.CustomerRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserRepository userRepository, CustomerRepository customerRepository,
                       PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public record AuthResponse(String accessToken, String tokenType, long expiresInSeconds,
                               String userId, String role, String displayName) {}

    @Transactional
    public AuthResponse register(AuthRequests.RegisterRequest request) {
        String email = request.email().trim().toLowerCase();
        if (userRepository.existsByEmail(email)) {
            throw ApiException.conflict("An account with this email already exists");
        }
        User user = new User(email, passwordEncoder.encode(request.password()),
                Role.CUSTOMER, request.displayName().trim());
        userRepository.save(user);
        customerRepository.save(new Customer(user.getId(), null, null));
        return tokenResponse(user);
    }

    @Transactional(readOnly = true)
    public AuthResponse login(AuthRequests.LoginRequest request) {
        User user = userRepository.findByEmail(request.email().trim().toLowerCase())
                .orElseThrow(() -> ApiException.unauthorized("Invalid email or password"));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw ApiException.unauthorized("Invalid email or password");
        }
        return tokenResponse(user);
    }

    @Transactional(readOnly = true)
    public MeResponse me(AuthPrincipal principal) {
        User user = userRepository.findById(principal.userId())
                .orElseThrow(() -> ApiException.unauthorized("Account no longer exists"));
        return new MeResponse(user.getId().toString(), user.getEmail(),
                user.getRole().name(), user.getDisplayName());
    }

    private AuthResponse tokenResponse(User user) {
        AuthPrincipal principal = new AuthPrincipal(user.getId(), user.getEmail(),
                user.getRole(), null);
        return new AuthResponse(jwtService.issueToken(principal), "Bearer",
                jwtService.ttlSeconds(), user.getId().toString(), user.getRole().name(),
                user.getDisplayName());
    }

    public record MeResponse(String userId, String email, String role, String displayName) {}
}
