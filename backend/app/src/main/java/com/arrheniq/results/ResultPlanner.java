package com.arrheniq.results;

import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.scheduling.ScheduleChanged;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Plans the tests of a study's time points (eSTAR BR-048): one {@code test_result} row (PLANNED) per time point
 * and specification test that the protocol's test x time-point matrix requires there; a time point added to the
 * study only gets every test of the specification. A protocol test that isn't in the study's specification gets no
 * result (it has no limits to test against). Idempotent: existing rows are kept, so it can run again for older
 * studies and after every schedule change. Runs in the caller's transaction (the audit context is open).
 */
@Component
class ResultPlanner {

    private final JdbcClient jdbc;
    private final AuditService audit;

    ResultPlanner(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @EventListener
    void on(ScheduleChanged event) {
        ensure(event.studyId());
    }

    /** Answers how many tests were newly planned. */
    int ensure(UUID studyId) {
        CurrentUser me = CurrentUserHolder.require();
        int planned = jdbc.sql("""
                INSERT INTO app.test_result (tenant_id, id, created_by, study_timepoint_id, spec_test_id, required)
                SELECT app.current_tenant(), gen_random_uuid(), ?, t.id, st.id, true
                  FROM app.study_timepoint t
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.spec_test st ON st.tenant_id = s.tenant_id AND st.spec_version_id = s.spec_version_id
                                       AND st.deleted_at IS NULL
                 WHERE t.study_id = ? AND t.deleted_at IS NULL AND t.status <> 'CANCELLED'
                   AND (t.protocol_timepoint_id IS NULL
                        OR EXISTS (SELECT 1 FROM app.protocol_matrix_cell c
                                     JOIN app.protocol_test pt ON pt.tenant_id = c.tenant_id
                                                              AND pt.id = c.protocol_test_id
                                    WHERE c.tenant_id = t.tenant_id
                                      AND c.protocol_timepoint_id = t.protocol_timepoint_id
                                      AND pt.test_method_id = st.test_method_id AND c.required
                                      AND c.deleted_at IS NULL AND pt.deleted_at IS NULL))
                   AND NOT EXISTS (SELECT 1 FROM app.test_result r
                                    WHERE r.tenant_id = t.tenant_id AND r.study_timepoint_id = t.id
                                      AND r.spec_test_id = st.id)
                """)
            .params(me.userId(), studyId)
            .update();
        if (planned > 0) {
            record Study(String code, UUID siteId) { }
            Study s = jdbc.sql("SELECT study_code, site_id FROM app.study WHERE id = ?").param(studyId)
                    .query((rs, _) -> new Study(rs.getString(1), rs.getObject(2, UUID.class))).single();
            audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                    new AuditEventDraft("RESULTS_PLANNED", "STUDY", studyId, null, s.code(), s.siteId(),
                            List.of(new FieldChange("results.planned", null, (long) planned)), null, null, null));
        }
        return planned;
    }
}
