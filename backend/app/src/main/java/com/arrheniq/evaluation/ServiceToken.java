package com.arrheniq.evaluation;

import org.jspecify.annotations.Nullable;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * The short-lived token the app sends to the statistics engine (ADR 0002): a JWT signed with HS256 and the secret
 * both share ({@code arrheniq.stats.secret}, at least 32 bytes). Claims: {@code iss} arrheniq-app, {@code aud}
 * arrheniq-stats, {@code iat}, {@code exp} one minute later, {@code jti}, and the tenant ({@code ten}) for the
 * engine's logs. The engine refuses anything else (stats/src/arrheniq_stats/auth.py). Pure.
 */
public final class ServiceToken {

    public static final int MIN_SECRET_BYTES = 32;
    static final long LIFETIME_SECONDS = 60;
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final String HEADER = B64.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}"
            .getBytes(StandardCharsets.UTF_8));

    private ServiceToken() {
    }

    /** A token issued at {@code now}, for the tenant if there is one. */
    public static String create(byte[] secret, @Nullable UUID tenant, Instant now, UUID tokenId) {
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("arrheniq.stats.secret must have at least " + MIN_SECRET_BYTES
                    + " bytes");
        }
        long iat = now.getEpochSecond();
        String claims = "{\"iss\":\"arrheniq-app\",\"aud\":\"arrheniq-stats\",\"iat\":" + iat + ",\"exp\":"
                + (iat + LIFETIME_SECONDS) + ",\"jti\":\"" + tokenId + "\""
                + (tenant == null ? "" : ",\"ten\":\"" + tenant + "\"") + "}";
        String unsigned = HEADER + "." + B64.encodeToString(claims.getBytes(StandardCharsets.UTF_8));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return unsigned + "." + B64.encodeToString(mac.doFinal(unsigned.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 not available", e);
        }
    }
}
