package com.arrheniq.notification;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Raises notifications (the API for other modules). Runs in the caller's transaction and tenant context. A notice
 * whose user and key were raised before is skipped, so a job may run as often as it likes.
 */
@Component
public class Notifications {

    private final JdbcClient jdbc;

    Notifications(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** True if the notice is new (raised now), false if it was raised before. */
    public boolean raise(Notice n) {
        return jdbc.sql("""
                INSERT INTO app.notification (tenant_id, id, user_id, kind, payload, dedupe_key)
                VALUES (app.current_tenant(), ?, ?, ?, jsonb_build_object('title', CAST(? AS text),
                        'detail', CAST(? AS text), 'link', CAST(? AS text)), ?)
                ON CONFLICT (tenant_id, user_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
                """)
            .params(UUID.randomUUID(), n.userId(), n.kind(), n.title(), n.detail(), n.link(), n.dedupeKey())
            .update() == 1;
    }
}
