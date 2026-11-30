package com.arrheniq.evaluation;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.testsupport.Requirement;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The app's side of the statistics engine (ADR 0002, ADR 0011), against a stand-in engine: the token and the
 * hashed canonical input are sent; exact numbers come back; refusals carry every reason; a wrong answer or an
 * unreachable or unconfigured engine is a 503, never a guess.
 */
@Requirement({"URS-EVA-004", "URS-EVA-005"})
class StatsClientTest {

    private static final String SECRET = "local-stats-secret-0123456789abcdef";
    private static final Map<String, Object> INPUT = Map.of("groups", List.of(Map.of("key", "3M",
            "values", List.of(new BigDecimal("99.10"), new BigDecimal("99.6")))));

    private HttpServer server;
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String answer = "{}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private StatsClient client(String secret) {
        return new StatsClient(new StatsProperties(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                secret, Duration.ofSeconds(5)), Clock.systemUTC());
    }

    @Test
    void sendsTheCanonicalInputWithItsHashAndReadsExactNumbers() {
        String hash = StatsClient.inputHash(INPUT);
        answer = """
                {"algorithm":"summary.stats","version":"1.0.0","inputHash":"%s","engine":"0.1.0",
                 "output":{"groups":[{"key":"3M","mean":99.35,"sd":0.3535533905932738}]},
                 "warnings":[{"code":"SD_UNDEFINED","message":"one value","field":"groups[0]"}]}""".formatted(hash);
        StatsClient.Answer a = client(SECRET).run("summary.stats@1.0.0", INPUT);
        assertEquals("{\"input\":{\"groups\":[{\"key\":\"3M\",\"values\":[99.1,99.6]}]},\"inputHash\":\"" + hash
                + "\"}", body.get());
        assertTrue(authorization.get().startsWith("Bearer ey"), authorization.get());
        assertEquals(new BigDecimal("0.3535533905932738"), a.output().path("groups").get(0).path("sd").decimalValue());
        assertEquals("summary.stats", a.algorithm());
        assertEquals("groups[0]", a.warnings().getFirst().field());
    }

    @Test
    void refusalsCarryEveryReason() {
        status = 422;
        answer = """
                {"errors":[{"code":"INSUFFICIENT_DATA","message":"no values","field":"groups[0].values"},
                           {"code":"INVALID_INPUT","message":"must be a number","field":"groups[1].values[0]"}]}""";
        StatsClient.Refused refused = assertThrows(StatsClient.Refused.class,
                () -> client(SECRET).run("summary.stats@1.0.0", INPUT));
        assertEquals(2, refused.issues().size());
        assertEquals("INSUFFICIENT_DATA", refused.issues().getFirst().code());
    }

    @Test
    void anAnswerForAnotherInputIsNotTrusted() {
        answer = "{\"inputHash\":\"" + "0".repeat(64) + "\",\"output\":{}}";
        ApiException e = assertThrows(ApiException.class, () -> client(SECRET).run("summary.stats@1.0.0", INPUT));
        assertEquals(503, e.status());
    }

    @Test
    void anUnreachableOrUnconfiguredEngineIsUnavailable() {
        assertEquals(503, assertThrows(ApiException.class, () -> client("").algorithms()).status());
        server.stop(0);
        assertEquals(503, assertThrows(ApiException.class, () -> client(SECRET).algorithms()).status());
    }

    @Test
    void listsTheAlgorithms() {
        answer = """
                {"engine":"0.1.0","algorithms":[{"id":"summary.stats","version":"1.0.0","title":"Summary",
                 "requirements":["URS-EVA-007"]}]}""";
        assertEquals(List.of(new StatsClient.Algorithm("summary.stats", "1.0.0", "Summary", List.of("URS-EVA-007"))),
                client(SECRET).algorithms());
    }
}
