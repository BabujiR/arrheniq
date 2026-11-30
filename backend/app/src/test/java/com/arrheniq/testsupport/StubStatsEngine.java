package com.arrheniq.testsupport;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A stand-in for the statistics engine in integration tests (the real one is tested in stats/): it answers
 * {@code /v1/algorithms} and {@code /v1/engine/...}, echoes the request's input hash, and returns a canned output or
 * refusal. Tests set {@link #answer} / {@link #status} and read {@link #lastBody}.
 */
public final class StubStatsEngine {

    public static final String SECRET = "it-stats-secret-0123456789abcdef-0123";
    private static final Pattern HASH = Pattern.compile("\"inputHash\":\"([0-9a-f]{64})\"");
    private static StubStatsEngine instance;

    private final HttpServer server;
    public volatile int status = 200;
    /** The output (200) or the errors array (422). */
    public volatile String answer = "{\"proposedShelfLife\":24}";
    public volatile String lastBody = "";

    private StubStatsEngine() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String out;
            int code;
            if (path.equals("/v1/algorithms")) {
                code = 200;
                out = "{\"engine\":\"stub\",\"algorithms\":[{\"id\":\"q1e.shelf-life\",\"version\":\"1.0.0\","
                        + "\"title\":\"Shelf life\",\"requirements\":[\"URS-EVA-003\"]}]}";
            } else {
                lastBody = body;
                Matcher m = HASH.matcher(body);
                String hash = m.find() ? m.group(1) : "";
                String ref = path.substring(path.lastIndexOf('/') + 1);
                code = status;
                out = code == 200
                        ? "{\"algorithm\":\"" + ref.split("@")[0] + "\",\"version\":\"" + ref.split("@")[1]
                          + "\",\"inputHash\":\"" + hash + "\",\"engine\":\"stub\",\"output\":" + answer
                          + ",\"warnings\":[]}"
                        : "{\"algorithm\":\"x\",\"version\":\"1.0.0\",\"inputHash\":\"" + hash + "\",\"errors\":"
                          + answer + "}";
            }
            byte[] bytes = out.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    public static synchronized StubStatsEngine get() {
        if (instance == null) {
            instance = new StubStatsEngine();
        }
        return instance;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}
