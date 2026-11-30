package com.arrheniq.scheduling;

import com.arrheniq.kernel.security.SystemOperation;
import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import com.arrheniq.notification.Notice;
import com.arrheniq.notification.NotificationMailer;
import com.arrheniq.notification.Notifications;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pull reminders (URS-SCH-006, eSTAR "Sample Pull Alert"): for every site, by the site's own calendar date,
 * <ul>
 *   <li>PULL_DUE: a scheduled pull is due within {@code notify.days_before_pull} days or its window is open;</li>
 *   <li>PULL_OVERDUE: the window has passed and the pull wasn't recorded (back-entered pulls excepted);</li>
 *   <li>TESTING_NOT_STARTED / TESTING_NOT_COMPLETED: {@code notify.days_after_pull_not_started} /
 *       {@code ..._not_completed} days after the pull / the start of testing, to the users who enter results there
 *       (off with {@code arrheniq.notifications.testing-reminders=false}).</li>
 * </ul>
 * Pull reminders go to every active user with {@code pull.perform} at the site, once per time point and pull date
 * (a date moved by hand reminds again). Then the email summaries are sent. Each tenant runs in its own transaction
 * under a transaction-scoped advisory lock, so several instances never remind twice. {@code asOf} replaces today
 * (every site's date) for tests and back-filling.
 */
@Component
public class PullReminders {

    private static final Logger LOG = LoggerFactory.getLogger(PullReminders.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);
    private static final int LOOK_AHEAD_DAYS = 60;

    private record Candidate(UUID timepointId, UUID studyId, String studyCode, UUID siteId, String timeZone,
                             String productCode, String lotNumber, String label, String status, LocalDate pullDate,
                             int windowBefore, int windowAfter, boolean backEntered, @Nullable LocalDate pulledOn,
                             @Nullable LocalDate testingStartedOn) { }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Notifications notifications;
    private final NotificationMailer mailer;
    private final boolean testingReminders;

    PullReminders(JdbcClient jdbc, PlatformTransactionManager txManager, Notifications notifications,
                  NotificationMailer mailer,
                  @Value("${arrheniq.notifications.testing-reminders:true}") boolean testingReminders) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.notifications = notifications;
        this.mailer = mailer;
        this.testingReminders = testingReminders;
    }

    /** Every active tenant; answers the number of reminders raised. */
    @SystemOperation
    public int runAll() {
        List<UUID> tenants = jdbc.sql("SELECT id FROM platform.tenant WHERE status = 'ACTIVE' ORDER BY id")
                .query((rs, _) -> Objects.requireNonNull(rs.getObject(1, UUID.class)))
                .list();
        int raised = 0;
        for (UUID tenant : tenants) {
            try {
                raised += run(tenant, null);
            } catch (RuntimeException e) {
                LOG.error("Pull reminders failed for tenant {}", tenant, e);      // the next tenant still runs
            }
        }
        return raised;
    }

    /** One tenant; answers the number of reminders raised (0 when another instance holds the lock). */
    @SystemOperation
    public int run(UUID tenant, @Nullable LocalDate asOf) {
        Integer raised = TenantContextHolder.callAs(TenantContext.system(tenant), () -> tx.execute(_ -> {
            boolean locked = jdbc.sql("SELECT pg_try_advisory_xact_lock(hashtext(?))")
                    .param("arrheniq.pull-reminders." + tenant).query(Boolean.class).single();
            if (!locked) {
                return 0;
            }
            int n = remind(asOf);
            mailer.sendPending();
            return n;
        }));
        return Objects.requireNonNullElse(raised, 0);
    }

    private int remind(@Nullable LocalDate asOf) {
        LocalDate horizon = (asOf == null ? LocalDate.now() : asOf).plusDays(LOOK_AHEAD_DAYS);
        List<Candidate> candidates = jdbc.sql("""
                SELECT t.id, s.id AS study_id, s.study_code, s.site_id, st.time_zone, p.code AS product_code,
                       s.lot_number, COALESCE(t.label, '') AS label, t.status, t.scheduled_date,
                       t.window_days_before, t.window_days_after, t.back_entered, t.pulled_on, t.testing_started_on
                  FROM app.study_timepoint t
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.site st ON st.tenant_id = s.tenant_id AND st.id = s.site_id
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                 WHERE t.deleted_at IS NULL AND s.deleted_at IS NULL AND s.status = 'APPROVED'
                   AND ((t.status = 'SCHEDULED' AND NOT t.back_entered AND t.scheduled_date <= ?)
                        OR t.status IN ('PULLED', 'IN_TESTING'))
                """)
            .param(horizon)
            .query((rs, _) -> new Candidate(rs.getObject("id", UUID.class), rs.getObject("study_id", UUID.class),
                    rs.getString("study_code"), rs.getObject("site_id", UUID.class), rs.getString("time_zone"),
                    rs.getString("product_code"), rs.getString("lot_number"), rs.getString("label"),
                    rs.getString("status"), rs.getObject("scheduled_date", LocalDate.class),
                    rs.getInt("window_days_before"), rs.getInt("window_days_after"), rs.getBoolean("back_entered"),
                    rs.getObject("pulled_on", LocalDate.class), rs.getObject("testing_started_on", LocalDate.class)))
            .list();
        Map<String, List<UUID>> recipients = new HashMap<>();
        Map<String, Integer> settings = new HashMap<>();
        int raised = 0;
        for (Candidate c : candidates) {
            LocalDate today = asOf != null ? asOf : LocalDate.now(ZoneId.of(c.timeZone()));
            Notice.Builder notice = reminder(c, today, settings);
            if (notice == null) {
                continue;
            }
            // pull reminders to who pulls, testing reminders to who enters results
            String permission = notice.kind().startsWith("PULL_") ? "pull.perform" : "result.enter";
            for (UUID user : recipients.computeIfAbsent(c.siteId() + "/" + permission,
                    _ -> holders(c.siteId(), permission))) {
                if (notifications.raise(notice.to(user))) {
                    raised++;
                }
            }
        }
        return raised;
    }

    /** The reminder this time point needs today, if any. */
    private Notice.@Nullable Builder reminder(Candidate c, LocalDate today, Map<String, Integer> settings) {
        String what = c.studyCode() + " " + c.label();
        String where = c.productCode() + " lot " + c.lotNumber();
        String link = "/studies/" + c.studyId();
        LocalDate windowFrom = c.pullDate().minusDays(c.windowBefore());
        LocalDate windowTo = c.pullDate().plusDays(c.windowAfter());
        String dates = "pull date " + DAY.format(c.pullDate()) + ", window " + DAY.format(windowFrom) + " – "
                + DAY.format(windowTo);
        switch (c.status()) {
            case "SCHEDULED" -> {
                if (c.backEntered()) {
                    return null;
                }
                if (today.isAfter(windowTo)) {
                    return new Notice.Builder("PULL_OVERDUE", "PULL_OVERDUE:" + c.timepointId() + ":" + c.pullDate(),
                            "Pull overdue: " + what, where + " · " + dates, link);
                }
                int before = setting("notify.days_before_pull", c.siteId(), settings);
                if (!today.isBefore(c.pullDate().minusDays(before)) || !today.isBefore(windowFrom)) {
                    return new Notice.Builder("PULL_DUE", "PULL_DUE:" + c.timepointId() + ":" + c.pullDate(),
                            "Pull due: " + what, where + " · " + dates, link);
                }
                return null;
            }
            case "PULLED" -> {
                LocalDate pulled = c.pulledOn();
                int days = setting("notify.days_after_pull_not_started", c.siteId(), settings);
                if (!testingReminders || pulled == null || c.testingStartedOn() != null
                        || !today.isAfter(pulled.plusDays(days))) {
                    return null;
                }
                return new Notice.Builder("TESTING_NOT_STARTED", "TESTING_NOT_STARTED:" + c.timepointId(),
                        "Testing not started: " + what, where + " · pulled " + DAY.format(pulled), link);
            }
            case "IN_TESTING" -> {
                LocalDate started = c.testingStartedOn();
                int days = setting("notify.days_after_pull_not_completed", c.siteId(), settings);
                if (!testingReminders || started == null || !today.isAfter(started.plusDays(days))) {
                    return null;
                }
                return new Notice.Builder("TESTING_NOT_COMPLETED", "TESTING_NOT_COMPLETED:" + c.timepointId(),
                        "Testing not completed: " + what, where + " · testing started " + DAY.format(started),
                        link);
            }
            default -> {
                return null;
            }
        }
    }

    /** Active users with the permission at the site (a role for all sites counts). */
    private List<UUID> holders(UUID siteId, String permission) {
        return new ArrayList<>(jdbc.sql("""
                SELECT DISTINCT u.id
                  FROM app.app_user u
                  JOIN app.user_site_role r ON r.tenant_id = u.tenant_id AND r.user_id = u.id AND r.deleted_at IS NULL
                  JOIN app.role_permission rp ON rp.tenant_id = r.tenant_id AND rp.role_id = r.role_id
                                             AND rp.deleted_at IS NULL AND rp.permission = ?
                 WHERE u.deleted_at IS NULL AND u.status <> 'DEACTIVATED'
                   AND (r.site_id IS NULL OR r.site_id = ?)
                   AND r.valid_from <= current_date AND (r.valid_to IS NULL OR r.valid_to >= current_date)
                """)
            .params(permission, siteId)
            .query((rs, _) -> Objects.requireNonNull(rs.getObject(1, UUID.class)))
            .list());
    }

    /** A whole-day tenant setting, the site's own value winning; 1 when missing or unreadable. */
    private int setting(String key, UUID siteId, Map<String, Integer> cache) {
        return cache.computeIfAbsent(key + "@" + siteId, _ -> {
            String value = jdbc.sql("""
                    SELECT value #>> '{}' FROM app.tenant_setting
                     WHERE setting_key = ? AND deleted_at IS NULL AND (site_id IS NULL OR site_id = ?)
                     ORDER BY site_id NULLS LAST LIMIT 1
                    """)
                .params(key, siteId).query(String.class).optional().orElse("1");
            try {
                return Math.max(0, Integer.parseInt(value.trim()));
            } catch (NumberFormatException e) {
                LOG.warn("Tenant setting {} is not a number: '{}'; using 1", key, value);
                return 1;
            }
        });
    }
}
