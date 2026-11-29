package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.study.StudyApproved;
import com.arrheniq.study.StudyTerminated;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Keeps a study's schedule in step with its workflow, synchronously in the study's transaction (a failure rolls
 * the whole step back):
 * <ul>
 *   <li>approved (URS-STU-005, URS-SCH-001/002): one time point per protocol time point, with calendar date, pull
 *       date, the rule that moved it and the pull window. Past pull dates need an attested back-entry; then they
 *       are flagged {@code back_entered} (URS-STU-007). The database refuses an approved study without time points
 *       (V15).</li>
 *   <li>terminated (URS-STU-009): remaining scheduled time points become TERMINATED with the reason.</li>
 * </ul>
 */
@Component
class ScheduleGenerator {

    private final JdbcClient jdbc;
    private final SchedulePlanner planner;
    private final SchedulingSettings settings;
    private final AuditService audit;
    private final ApplicationEventPublisher events;

    ScheduleGenerator(JdbcClient jdbc, SchedulePlanner planner, SchedulingSettings settings, AuditService audit,
                      ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.planner = planner;
        this.settings = settings;
        this.audit = audit;
        this.events = events;
    }

    @EventListener
    void on(StudyApproved study) {
        List<SchedulePlanner.Planned> planned = planner.plan(study.protocolVersionId(), study.siteId(),
                study.onStabilityDate());
        LocalDate today = planner.today(study.siteId());
        List<String> past = SchedulePlanner.past(planned, today);
        if (!past.isEmpty() && !study.backEntryAttested()) {
            throw ApiException.invalid(List.of(new ApiException.FieldError("onStabilityDate", "BACK_ENTRY",
                    "pull dates before today: " + String.join(", ", past)
                            + ". The back-entry must be attested before the study is approved")));
        }
        int window = settings.windowDays(study.siteId());
        CurrentUser me = CurrentUserHolder.require();
        List<FieldChange> changes = new ArrayList<>();
        changes.add(new FieldChange("scheduleAlgorithm", null, PullDateCalculator.ALGORITHM));
        for (int seq = 0; seq < planned.size(); seq++) {
            SchedulePlanner.Planned p = planned.get(seq);
            boolean backEntered = study.backEntryAttested() && p.date().scheduledDate().isBefore(today);
            jdbc.sql("""
                    INSERT INTO app.study_timepoint (tenant_id, id, created_by, study_id, protocol_timepoint_id, seq,
                                                     value, unit, label, calculated_date, scheduled_date,
                                                     date_rule_applied, window_days_before, window_days_after,
                                                     units_planned, back_entered)
                    VALUES (app.current_tenant(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)
                // as a list: date_rule_applied may be NULL (JdbcClient's varargs are declared non-null)
                .params(Arrays.asList(UUID.randomUUID(), me.userId(), study.studyId(), p.source().id(), seq,
                        p.value(), p.date().unit(), p.label(), p.date().calculatedDate(), p.date().scheduledDate(),
                        p.date().ruleApplied(), window, window, p.source().unitsPlanned(), backEntered))
                .update();
            changes.add(new FieldChange("tp." + p.label() + ".pullDate", null,
                    p.date().scheduledDate() + (backEntered ? " (back-entered)" : "")));
        }
        jdbc.sql("UPDATE app.study SET schedule_algorithm = ? WHERE id = ?")
                .params(PullDateCalculator.ALGORITHM, study.studyId())
                .update();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft("SCHEDULE_GENERATE", "STUDY", study.studyId(), null, study.studyCode(),
                        study.siteId(), changes, null, null, null));
        events.publishEvent(new ScheduleChanged(study.studyId()));
    }

    @EventListener
    void on(StudyTerminated study) {
        CurrentUser me = CurrentUserHolder.require();
        List<String> labels = jdbc.sql("""
                UPDATE app.study_timepoint SET status = 'TERMINATED', status_reason = ?, version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE study_id = ? AND status = 'SCHEDULED' AND deleted_at IS NULL
                RETURNING COALESCE(label, '')
                """)
            .params(study.reason(), me.userId(), study.studyId())
            .query((rs, _) -> rs.getString(1))
            .list();
        if (labels.isEmpty()) {
            return;
        }
        List<FieldChange> changes = labels.stream()
                .map(l -> new FieldChange("tp." + l + ".status", "SCHEDULED", "TERMINATED"))
                .toList();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft("SCHEDULE_TERMINATE", "STUDY", study.studyId(), null, study.studyCode(),
                        study.siteId(), changes, null, study.reason(), null));
    }
}
