package com.arrheniq.scheduling;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Reads the inventory settings of a site: {@code inventory.partial_pull_allowed} (BR-038) and
 * {@code inventory.extras_allowed} (BR-037), each true or false; a site-level row wins over the tenant default.
 * A missing or unreadable value is a configuration error, not a silent default (ADR 0011).
 */
@Component
class InventorySettings {

    static final String PARTIAL = "inventory.partial_pull_allowed";
    static final String EXTRAS = "inventory.extras_allowed";

    private final JdbcClient jdbc;

    InventorySettings(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean partialPullAllowed(UUID siteId) {
        return flag(PARTIAL, siteId);
    }

    boolean extrasAllowed(UUID siteId) {
        return flag(EXTRAS, siteId);
    }

    private boolean flag(String key, UUID siteId) {
        String value = jdbc.sql("""
                SELECT value #>> '{}' FROM app.tenant_setting
                 WHERE setting_key = ? AND deleted_at IS NULL AND (site_id IS NULL OR site_id = ?)
                 ORDER BY site_id NULLS LAST LIMIT 1
                """)
            .params(key, siteId).query(String.class).optional()
            .orElseThrow(() -> new IllegalStateException("tenant setting " + key + " is missing"));
        return switch (value.trim()) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException("tenant setting " + key + " must be true or false: '" + value + "'");
        };
    }
}
