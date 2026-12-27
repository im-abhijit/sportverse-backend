package co.sportverse.sportverse_backend.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class PartnerTokenServiceTest {
    private final PartnerTokenService tokens = new PartnerTokenService("a".repeat(32));

    @Test
    void acceptsItsOwnToken() {
        assertEquals("owner:1", tokens.partnerIdFrom("Bearer " + tokens.issue("owner:1")));
    }

    @Test
    void rejectsForgedExpiredAndMalformedTokens() {
        String token = tokens.issue("owner");
        String other = tokens.issue("someone-else");
        String swapped = other.substring(0, other.indexOf('.')) + token.substring(token.indexOf('.'));
        assertNull(tokens.partnerIdFrom("Bearer " + swapped));
        assertNull(tokens.partnerIdFrom("Bearer " + new PartnerTokenService("b".repeat(32)).issue("owner")));
        assertNull(tokens.partnerIdFrom("Bearer " + tokens.issue("owner", Instant.now().minusSeconds(1))));
        for (String bad : new String[]{null, "", token, "Bearer ", "Bearer .", "Bearer a.b", "Bearer a.b.c"}) {
            assertNull(tokens.partnerIdFrom(bad));
        }
    }

    @Test
    void staysClosedWithoutASecret() {
        PartnerTokenService unset = new PartnerTokenService("");
        assertNull(unset.issue("owner"));
        assertNull(unset.partnerIdFrom("Bearer " + tokens.issue("owner")));
        assertThrows(IllegalArgumentException.class, () -> new PartnerTokenService("short"));
    }
}
