package com.arrheniq.study;

import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.notification.Notice;
import com.arrheniq.notification.Notifications;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Study completion (carried from S4; eSTAR closed a study by hand): an APPROVED study is COMPLETED, with when and
 * by whom, once none of its time points is left to pull or test (each COMPLETED, TERMINATED or CANCELLED). The
 * stability managers at the site are told. When an approved result is reopened the study goes back to APPROVED
 * with the reason. Runs synchronously in the caller's transaction.
 */
@Component
class StudyCompletion {

    static final String OPEN_TIMEPOINTS = "('SCHEDULED', 'PULLED', 'IN_TESTING')";

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Notifications notifications;

    StudyCompletion(JdbcClient jdbc, AuditService audit, Notifications notifications) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.notifications = notifications;
    }

    private record Row(String status, long version, String studyCode, UUID siteId, String productCode,
                       String lotNumber, String conditionCode, boolean open) { }

    @EventListener
    void on(StudyProgressChanged event) {
        Row s = jdbc.sql("""
                SELECT s.status, s.version, s.study_code, s.site_id, p.code AS product_code, s.lot_number,
                       s.condition_code,
                       EXISTS (SELECT 1 FROM app.study_timepoint t
                                WHERE t.tenant_id = s.tenant_id AND t.study_id = s.id AND t.deleted_at IS NULL
                                  AND t.status IN %s) AS open
                  FROM app.study s
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                 WHERE s.id = ? AND s.deleted_at IS NULL
                   FOR UPDATE OF s
                """.formatted(OPEN_TIMEPOINTS))
            .param(event.studyId())
            .query((rs, _) -> new Row(rs.getString("status"), rs.getLong("version"), rs.getString("study_code"),
                    rs.getObject("site_id", UUID.class), rs.getString("product_code"), rs.getString("lot_number"),
                    rs.getString("condition_code"), rs.getBoolean("open")))
            .optional().orElse(null);
        if (s == null) {
            return;
        }
        CurrentUser me = CurrentUserHolder.require();
        if (s.status().equals("APPROVED") && !s.open()) {
            jdbc.sql("""
                    UPDATE app.study SET status = 'COMPLETED', completed_at = clock_timestamp(), completed_by = ?,
                           version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ?
                    """)
                .params(me.userId(), me.userId(), event.studyId()).update();
            record(me, "STUDY_COMPLETE", event.studyId(), s, "APPROVED", "COMPLETED", null,
                    "Every time point is completed, terminated or cancelled");
            tellManagers(me, event.studyId(), s);
        } else if (s.status().equals("COMPLETED") && s.open()) {
            jdbc.sql("""
                    UPDATE app.study SET status = 'APPROVED', completed_at = NULL, completed_by = NULL,
                           version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ?
                    """)
                .params(me.userId(), event.studyId()).update();
            record(me, "STUDY_REOPEN", event.studyId(), s, "COMPLETED", "APPROVED", "COMPLETED",
                    event.reason() == null ? "A time point was reopened" : event.reason());
        }
    }

    private void record(CurrentUser me, String action, UUID studyId, Row s, String from, String to,
                        @Nullable String statusBefore, String reason) {
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(action, "STUDY", studyId, s.version() + 1, s.studyCode(), s.siteId(),
                        List.of(new FieldChange("status", from, to)), statusBefore, reason, null));
    }

    private void tellManagers(CurrentUser me, UUID studyId, Row s) {
        Notice.Builder notice = new Notice.Builder("STUDY_COMPLETED", "STUDY_COMPLETED:" + studyId + ":" + s.version(),
                "Study completed: " + s.studyCode(), s.productCode() + " lot " + s.lotNumber() + " · "
                + s.conditionCode(), "/studies/" + studyId);
        List<UUID> managers = jdbc.sql("""
                SELECT DISTINCT u.id
                  FROM app.app_user u
                  JOIN app.user_site_role ur ON ur.tenant_id = u.tenant_id AND ur.user_id = u.id
                                            AND ur.deleted_at IS NULL
                  JOIN app.role_permission rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                                             AND rp.deleted_at IS NULL AND rp.permission = 'study.create'
                 WHERE u.deleted_at IS NULL AND u.status <> 'DEACTIVATED'
                   AND (ur.site_id IS NULL OR ur.site_id = ?)
                   AND ur.valid_from <= current_date AND (ur.valid_to IS NULL OR ur.valid_to >= current_date)
                """)
            .param(s.siteId()).query(UUID.class).list();
        for (UUID user : managers) {
            if (!user.equals(me.userId())) {
                notifications.raise(notice.to(user));
            }
        }
    }
}
