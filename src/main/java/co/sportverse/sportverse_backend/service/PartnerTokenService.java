package co.sportverse.sportverse_backend.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * Signed sign-in tokens for partners: base64url("expiryEpochSeconds:partnerId") + "." + HMAC-SHA256.
 * Without PARTNER_TOKEN_SECRET no token is issued or accepted, so protected endpoints stay closed.
 */
@Service
public class PartnerTokenService {

    private static final Duration LIFETIME = Duration.ofDays(180);
    private static final int MIN_SECRET_LENGTH = 32;
    private static final String BEARER = "Bearer ";

    private final byte[] secret;

    public PartnerTokenService(@Value("${PARTNER_TOKEN_SECRET:}") String secret) {
        if (!secret.isEmpty() && secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException("PARTNER_TOKEN_SECRET must be at least " + MIN_SECRET_LENGTH + " characters");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    /** Returns null when no secret is configured. */
    public String issue(String partnerId) {
        return issue(partnerId, Instant.now().plus(LIFETIME));
    }

    String issue(String partnerId, Instant expiry) {
        if (secret.length == 0) {
            return null;
        }
        String payload = encode((expiry.getEpochSecond() + ":" + partnerId).getBytes(StandardCharsets.UTF_8));
        return payload + "." + encode(sign(payload));
    }

    /** Returns the signed-in partner's id, or null when the Authorization header is missing, forged or expired. */
    public String partnerIdFrom(String authorizationHeader) {
        if (secret.length == 0 || authorizationHeader == null || !authorizationHeader.startsWith(BEARER)) {
            return null;
        }
        String[] parts = authorizationHeader.substring(BEARER.length()).trim().split("\\.", -1);
        if (parts.length != 2) {
            return null;
        }
        byte[] expected = encode(sign(parts[0])).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, parts[1].getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        String[] payload = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8).split(":", 2);
        return Instant.now().getEpochSecond() < Long.parseLong(payload[0]) ? payload[1] : null;
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign partner token", e);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
