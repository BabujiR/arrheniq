package com.arrheniq.evaluation;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;

/**
 * The statistics engine ({@code arrheniq.stats.*}).
 *
 * @param baseUrl where arrheniq-stats listens (internal network only)
 * @param secret  the service-token secret shared with the engine (at least 32 bytes; from a secret store, never in
 *                the repository except the local dev value); blank = the engine isn't configured
 * @param timeout connect and request timeout
 */
@ConfigurationProperties("arrheniq.stats")
public record StatsProperties(
        @DefaultValue("http://localhost:8090") URI baseUrl,
        @Nullable String secret,
        @DefaultValue("30s") Duration timeout) {
}
