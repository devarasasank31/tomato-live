package com.tomato.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.common.security.Role;
import com.tomato.config.AppProperties;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static AppProperties properties(long ttlMinutes) {
        return new AppProperties(
                new AppProperties.Jwt("unit-test-secret-0123456789abcdef0123456789", ttlMinutes),
                new AppProperties.Payment("whsec_test", 300),
                new AppProperties.Dispatch(30, "dispatch-workers", "worker-1", 2000, 5, 2000,
                        12, 5000, 500, 50),
                new AppProperties.Rider(60, 15, 5000, 2500, 15000, 50),
                new AppProperties.Eta(18.0, 75, 60),
                new AppProperties.Eval(false),
                new AppProperties.Llm("", "", "", 20),
                new AppProperties.Cors("http://localhost:5173"),
                new AppProperties.Order(3000));
    }

    @Test
    void roundTripsPrincipal() {
        JwtService service = new JwtService(properties(10));
        AuthPrincipal original = new AuthPrincipal(UUID.randomUUID(), "rider@example.com",
                Role.RIDER, null);

        String token = service.issueToken(original);
        AuthPrincipal parsed = service.parse(token);

        assertThat(parsed).isNotNull();
        assertThat(parsed.userId()).isEqualTo(original.userId());
        assertThat(parsed.email()).isEqualTo(original.email());
        assertThat(parsed.role()).isEqualTo(Role.RIDER);
        assertThat(parsed.jti()).isNotBlank();
    }

    @Test
    void rejectsGarbageAndEmptyTokens() {
        JwtService service = new JwtService(properties(10));
        assertThat(service.parse("not-a-token")).isNull();
        assertThat(service.parse("")).isNull();
        assertThat(service.parse(null)).isNull();
    }

    @Test
    void rejectsTokenSignedWithDifferentKey() {
        JwtService signer = new JwtService(properties(10));
        JwtService verifier = new JwtService(new AppProperties(
                new AppProperties.Jwt("a-completely-different-secret-value-1234567890", 10),
                new AppProperties.Payment("whsec_test", 300),
                new AppProperties.Dispatch(30, "g", "c", 2000, 5, 2000, 12, 5000, 500, 50),
                new AppProperties.Rider(60, 15, 5000, 2500, 15000, 50),
                new AppProperties.Eta(18.0, 75, 60),
                new AppProperties.Eval(false),
                new AppProperties.Llm("", "", "", 20),
                new AppProperties.Cors("http://localhost:5173"),
                new AppProperties.Order(3000)));

        String token = signer.issueToken(
                new AuthPrincipal(UUID.randomUUID(), "a@b.com", Role.CUSTOMER, null));
        assertThat(verifier.parse(token)).isNull();
    }

    @Test
    void rejectsExpiredToken() {
        JwtService service = new JwtService(properties(0));
        String token = service.issueToken(
                new AuthPrincipal(UUID.randomUUID(), "a@b.com", Role.CUSTOMER, null));
        assertThat(service.parse(token)).isNull();
    }
}
