package com.arrheniq.evaluation;

import com.arrheniq.testsupport.Requirement;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The service token for the statistics engine (ADR 0002). The engine's tests verify the token below
 * (stats/tests/test_auth.py), so both sides agree on the format.
 */
@Requirement("URS-SEC-001")
class ServiceTokenTest {

    private static final byte[] SECRET = "local-stats-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8);

    @Test
    void theTokenTheEngineAccepts() {
        String token = ServiceToken.create(SECRET, UUID.fromString("a0000000-0000-4000-8000-00000000000a"),
                Instant.ofEpochSecond(1796000000L), UUID.fromString("11111111-2222-4333-8444-555555555555"));
        assertEquals("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJhcnJoZW5pcS1hcHAiLCJhdWQiOiJhcnJoZW5pcS1zdGF0cyIs"
                + "ImlhdCI6MTc5NjAwMDAwMCwiZXhwIjoxNzk2MDAwMDYwLCJqdGkiOiIxMTExMTExMS0yMjIyLTQzMzMtODQ0NC01NTU1NTU1NTU1"
                + "NTUiLCJ0ZW4iOiJhMDAwMDAwMC0wMDAwLTQwMDAtODAwMC0wMDAwMDAwMDAwMGEifQ.HF_DUmcwBdElmzIoLoawUjq0kaJoTSp3x"
                + "6-ck0-lHEk", token);
    }

    @Test
    void signedWithTheSecretAndShortLived() throws Exception {
        String token = ServiceToken.create(SECRET, null, Instant.ofEpochSecond(100), UUID.randomUUID());
        String[] parts = token.split("\\.");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET, "HmacSHA256"));
        String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(
                mac.doFinal((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII)));
        assertEquals(expected, parts[2]);
        String claims = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        assertTrue(claims.contains("\"iat\":100,\"exp\":160") && !claims.contains("ten"), claims);
    }

    @Test
    void aShortSecretIsRefused() {
        assertThrows(IllegalStateException.class, () -> ServiceToken.create("short".getBytes(StandardCharsets.UTF_8),
                null, Instant.now(), UUID.randomUUID()));
    }
}
