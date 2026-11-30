package com.arrheniq.evaluation;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.audit.CanonicalJson;
import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.Serial;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Calls the statistics engine (ADR 0002, architecture-overview §4.2). Every call carries a fresh service token
 * ({@link ServiceToken}); an evaluation sends its input as ArrheniQ canonical JSON with its SHA-256, and the engine
 * checks the hash, so what was evaluated is exactly what the app hashed and will store (ADR 0011). Numbers in the
 * answer are read as {@link BigDecimal}, never as doubles, so they are stored and hashed exactly as the engine
 * wrote them.
 */
@Component
@EnableConfigurationProperties(StatsProperties.class)
public class StatsClient {

    private static final Logger LOG = LoggerFactory.getLogger(StatsClient.class);
    private static final Pattern REF = Pattern.compile("[a-z][a-z0-9]*(\\.[a-z][a-z0-9-]*)+@\\d+\\.\\d+\\.\\d+");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    /** An error or warning from the engine: stable code, message, and where in the input. */
    public record Issue(String code, String message, @Nullable String field) { }

    /** A registered algorithm. */
    public record Algorithm(String id, String version, String title, List<String> requirements) { }

    /** What the engine answered for an evaluation: the output (exact numbers) and warnings. */
    public record Answer(String algorithm, String version, String inputHash, String engine, JsonNode output,
                         List<Issue> warnings) { }

    /** The engine refused the input (insufficient or invalid data, URS-EVA-004): every reason. */
    public static final class Refused extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
        private final transient List<Issue> issues;

        Refused(List<Issue> issues) {
            super("the statistics engine refused the input");
            this.issues = List.copyOf(issues);
        }

        public List<Issue> issues() {
            return issues;
        }
    }

    private final StatsProperties props;
    private final Clock clock;
    private final HttpClient http;

    StatsClient(StatsProperties props) {
        this(props, Clock.systemUTC());
    }

    StatsClient(StatsProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(props.timeout())
                .build();
    }

    /** The SHA-256 (hex) of the canonical JSON of an input: what the engine checks and the evaluation stores. */
    public static String inputHash(Map<String, ? extends @Nullable Object> input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(CanonicalJson.write(input).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs {@code id@version} on the input; {@link Refused} when the engine refuses it. */
    public Answer run(String algorithmRef, Map<String, ? extends @Nullable Object> input) {
        if (!REF.matcher(algorithmRef).matches()) {
            throw new IllegalArgumentException("not an algorithm reference: " + algorithmRef);
        }
        String hash = inputHash(input);
        String body = "{\"input\":" + CanonicalJson.write(input) + ",\"inputHash\":\"" + hash + "\"}";
        Reply reply = send(HttpRequest.newBuilder(uri("/v1/engine/" + algorithmRef))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
        JsonNode json = reply.json();
        switch (reply.status()) {
            case 200 -> {
                String answeredHash = json.path("inputHash").asString("");
                if (!answeredHash.equals(hash)) {
                    throw unavailable("the engine answered for another input", null);
                }
                return new Answer(json.path("algorithm").asString(""), json.path("version").asString(""), hash,
                        json.path("engine").asString(""), json.path("output"), issues(json.path("warnings")));
            }
            case 422 -> throw new Refused(issues(json.path("errors")));
            case 404 -> throw new IllegalArgumentException("the engine has no algorithm " + algorithmRef);
            default -> throw unavailable("the engine answered " + reply.status(), null);
        }
    }

    /** The engine's version and algorithms (also a connectivity check). */
    public List<Algorithm> algorithms() {
        Reply reply = send(HttpRequest.newBuilder(uri("/v1/algorithms")).GET());
        if (reply.status() != 200) {
            throw unavailable("the engine answered " + reply.status(), null);
        }
        List<Algorithm> out = new ArrayList<>();
        for (JsonNode a : reply.json().path("algorithms")) {
            List<String> requirements = new ArrayList<>();
            for (JsonNode r : a.path("requirements")) {
                requirements.add(r.asString(""));
            }
            out.add(new Algorithm(a.path("id").asString(""), a.path("version").asString(""),
                    a.path("title").asString(""), requirements));
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private record Reply(int status, JsonNode json) { }

    private Reply send(HttpRequest.Builder request) {
        String secret = props.secret();
        if (secret == null || secret.isBlank()) {
            throw unavailable("the statistics engine isn't configured (arrheniq.stats.secret)", null);
        }
        UUID tenant = TenantContextHolder.current().map(TenantContext::tenantId).orElse(null);
        String token = ServiceToken.create(secret.getBytes(StandardCharsets.UTF_8), tenant, clock.instant(),
                UUID.randomUUID());
        HttpRequest built = request.header("Authorization", "Bearer " + token).header("Accept", "application/json")
                .timeout(props.timeout()).build();
        try {
            HttpResponse<String> response = http.send(built,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode json = response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body());
            return new Reply(response.statusCode(), json);
        } catch (IOException | JacksonException e) {
            throw unavailable("the statistics engine can't be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable("interrupted while calling the statistics engine", e);
        }
    }

    private URI uri(String path) {
        String base = props.baseUrl().toString();
        return URI.create(base.endsWith("/") ? base.substring(0, base.length() - 1) + path : base + path);
    }

    private static List<Issue> issues(JsonNode list) {
        List<Issue> out = new ArrayList<>();
        for (JsonNode i : list) {
            JsonNode field = i.get("field");
            out.add(new Issue(i.path("code").asString(""), i.path("message").asString(""),
                    field == null || field.isNull() ? null : field.asString()));
        }
        return out;
    }

    private static ApiException unavailable(String why, @Nullable Exception cause) {
        LOG.warn("Statistics engine: {}", why, cause);
        return new ApiException(503, "ARQ-STATS-001", "The statistics engine is not available", List.of());
    }
}
