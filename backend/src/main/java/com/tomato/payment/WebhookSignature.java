package com.tomato.payment;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Verifies the provider's `X-Signature: t=&lt;unix seconds&gt;,v1=&lt;hex&gt;` header using
 * HMAC-SHA256 over the exact bytes of the raw request body ({@code t + "." + body}).
 */
@Component
public class WebhookSignature {

    private final byte[] secret;
    private final long toleranceSeconds;

    public WebhookSignature(AppProperties properties) {
        this.secret = properties.payment().webhookSecret().getBytes(StandardCharsets.UTF_8);
        this.toleranceSeconds = properties.payment().timestampToleranceSeconds();
    }

    public void verify(String rawBody, String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            throw ApiException.unauthorized("Missing X-Signature header");
        }
        Map<String, String> parts = parseHeader(headerValue);
        String timestamp = parts.get("t");
        String provided = parts.get("v1");
        if (timestamp == null || provided == null) {
            throw ApiException.unauthorized("Malformed X-Signature header");
        }

        long signedAt;
        try {
            signedAt = Long.parseLong(timestamp);
        } catch (NumberFormatException ex) {
            throw ApiException.unauthorized("Invalid signature timestamp");
        }
        long skew = Math.abs(Instant.now().getEpochSecond() - signedAt);
        if (skew > toleranceSeconds) {
            throw ApiException.unauthorized("Signature timestamp outside allowed tolerance");
        }

        String expected = hmacHex(timestamp + "." + rawBody);
        if (!constantTimeEquals(expected, provided.toLowerCase(Locale.ROOT))) {
            throw ApiException.unauthorized("Signature verification failed");
        }
    }

    private static Map<String, String> parseHeader(String headerValue) {
        Map<String, String> parts = new HashMap<>();
        for (String segment : headerValue.split(",")) {
            int eq = segment.indexOf('=');
            if (eq > 0) {
                parts.put(segment.substring(0, eq).trim(),
                        segment.substring(eq + 1).trim());
            }
        }
        return parts;
    }

    private String hmacHex(String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.InvalidKeyException | java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("HMAC-SHA256 is required by the JVM", ex);
        }
    }

    static boolean constantTimeEquals(String expected, String provided) {
        if (expected.length() != provided.length()) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    /** Exposed for tests that need to sign a body the way the provider does. */
    public String sign(long epochSeconds, String rawBody) {
        return "t=" + epochSeconds + ",v1=" + hmacHex(epochSeconds + "." + rawBody);
    }
}
