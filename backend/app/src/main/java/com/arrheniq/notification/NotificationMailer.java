package com.arrheniq.notification;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Emails each user one summary of the notifications not emailed yet (URS-SCH-006), then marks them emailed. Off
 * unless {@code arrheniq.notifications.email.enabled} and a mail server ({@code spring.mail.host}) are configured;
 * locally Mailpit (infra/compose, http://localhost:8025) catches the mail. A failed send is retried on the next run.
 * Runs in the caller's transaction and tenant context.
 */
@Component
public class NotificationMailer {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationMailer.class);

    private final JdbcClient jdbc;
    private final ObjectProvider<JavaMailSender> mail;
    private final boolean enabled;
    private final String from;
    private final String baseUrl;

    NotificationMailer(JdbcClient jdbc, ObjectProvider<JavaMailSender> mail,
                       @Value("${arrheniq.notifications.email.enabled:false}") boolean enabled,
                       @Value("${arrheniq.notifications.email.from:ArrheniQ <no-reply@arrheniq.local>}") String from,
                       @Value("${arrheniq.notifications.email.base-url:http://localhost:5173}") String baseUrl) {
        this.jdbc = jdbc;
        this.mail = mail;
        this.enabled = enabled;
        this.from = from;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    private record Pending(UUID id, UUID userId, String email, String name, String title, String detail,
                           String link) { }

    /** Sends the summaries; answers how many emails were sent. */
    public int sendPending() {
        JavaMailSender sender = mail.getIfAvailable();
        if (!enabled || sender == null) {
            return 0;
        }
        Map<UUID, List<Pending>> byUser = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT n.id, n.user_id, u.email, u.display_name, n.payload ->> 'title' AS title,
                       n.payload ->> 'detail' AS detail, n.payload ->> 'link' AS link
                  FROM app.notification n
                  JOIN app.app_user u ON u.tenant_id = n.tenant_id AND u.id = n.user_id
                 WHERE n.emailed_at IS NULL AND n.read_at IS NULL AND u.status <> 'DEACTIVATED'
                 ORDER BY n.user_id, n.created_at
                """)
            .query((rs, _) -> new Pending(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                    rs.getString("email"), rs.getString("display_name"), text(rs.getString("title")),
                    text(rs.getString("detail")), text(rs.getString("link"))))
            .list()
            .forEach(p -> byUser.computeIfAbsent(p.userId(), _ -> new ArrayList<>()).add(p));
        int sent = 0;
        for (List<Pending> list : byUser.values()) {
            Pending first = list.getFirst();
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(first.email());
            message.setSubject("ArrheniQ: " + list.size() + (list.size() == 1 ? " reminder" : " reminders"));
            StringBuilder body = new StringBuilder("Hello " + first.name() + ",\n\n");
            for (Pending p : list) {
                body.append("• ").append(p.title()).append('\n').append("  ").append(p.detail()).append('\n')
                        .append("  ").append(baseUrl).append(p.link()).append("\n\n");
            }
            body.append("Open ArrheniQ to see all reminders: ").append(baseUrl).append("/\n");
            message.setText(body.toString());
            try {
                sender.send(message);
            } catch (MailException e) {
                LOG.warn("Reminder email to user {} not sent; retried on the next run", first.userId(), e);
                continue;
            }
            for (Pending p : list) {
                jdbc.sql("UPDATE app.notification SET emailed_at = clock_timestamp() WHERE id = ?").param(p.id())
                        .update();
            }
            sent++;
        }
        return sent;
    }

    private static String text(@Nullable String s) {
        return s == null ? "" : s;
    }
}
