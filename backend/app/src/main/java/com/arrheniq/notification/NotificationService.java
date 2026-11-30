package com.arrheniq.notification;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.security.AuthenticatedOnly;
import com.arrheniq.kernel.security.CurrentUserHolder;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** The signed-in user's notifications: the latest 50 and the unread count; marking them read. */
@Service
public class NotificationService {

    static final int LIMIT = 50;

    /** One notification as the bell shows it. */
    public record Item(UUID id, String kind, String title, String detail, String link, OffsetDateTime createdAt,
                       @Nullable OffsetDateTime readAt) { }

    public record Inbox(int unread, List<Item> items) { }

    private final JdbcClient jdbc;

    NotificationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @AuthenticatedOnly
    @Transactional(readOnly = true)
    public Inbox mine() {
        UUID me = CurrentUserHolder.require().userId();
        int unread = jdbc.sql("SELECT count(*) FROM app.notification WHERE user_id = ? AND read_at IS NULL")
                .param(me).query(Integer.class).single();
        List<Item> items = jdbc.sql("""
                SELECT id, kind, payload ->> 'title' AS title, payload ->> 'detail' AS detail,
                       payload ->> 'link' AS link, created_at, read_at
                  FROM app.notification WHERE user_id = ?
                 ORDER BY created_at DESC, id LIMIT ?
                """)
            .params(me, LIMIT)
            .query((rs, _) -> new Item(rs.getObject("id", UUID.class), rs.getString("kind"),
                    nonNull(rs.getString("title")), nonNull(rs.getString("detail")), nonNull(rs.getString("link")),
                    rs.getObject("created_at", OffsetDateTime.class), rs.getObject("read_at", OffsetDateTime.class)))
            .list();
        return new Inbox(unread, items);
    }

    @AuthenticatedOnly
    @Transactional
    public Inbox markRead(UUID id) {
        int n = jdbc.sql("UPDATE app.notification SET read_at = COALESCE(read_at, clock_timestamp())"
                        + " WHERE id = ? AND user_id = ?")
                .params(id, CurrentUserHolder.require().userId()).update();
        if (n != 1) {
            throw ApiException.notFound("Notification");
        }
        return mine();
    }

    @AuthenticatedOnly
    @Transactional
    public Inbox markAllRead() {
        jdbc.sql("UPDATE app.notification SET read_at = clock_timestamp() WHERE user_id = ? AND read_at IS NULL")
                .param(CurrentUserHolder.require().userId()).update();
        return mine();
    }

    private static String nonNull(@Nullable String s) {
        return s == null ? "" : s;
    }
}
