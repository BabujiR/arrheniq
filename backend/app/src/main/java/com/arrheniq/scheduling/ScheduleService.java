package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.Access;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.study.StudyDetails;
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudyProgressChanged;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * A study's schedule: reading it (URS-SCH-001/004/007) and changing it after approval (URS-SCH-003): moving one
 * pull date, adding a time point to this study only, cancelling a time point. Changes need {@code
 * schedule.change_date} at the study's site and a reason; each is one audit event on the study. Only SCHEDULED
 * time points change; nothing is ever deleted.
 */
@Service
public class ScheduleService {

    static final String MANUAL = "MANUAL";
    private static final int MAX_REASON = 1000;

    /** A stored time point. */
    private record Tp(UUID id, long version, int seq, String label, long value, String unit,
                      LocalDate calculatedDate, LocalDate pullDate, @Nullable String ruleApplied, int windowBefore,
                      int windowAfter, int unitsPlanned, String status, @Nullable String statusReason,
                      boolean fromProtocol, boolean backEntered, @Nullable LocalDate pulledOn,
                      @Nullable String pulledBy, @Nullable String pulledOutOfWindow) {

        StudyTimepointView view(LocalDate today) {
            LocalDate from = pullDate.minusDays(windowBefore);
            LocalDate to = pullDate.plusDays(windowAfter);
            return new StudyTimepointView(id, version, seq, label, value, unit, calculatedDate, pullDate, ruleApplied,
                    from, to, unitsPlanned, status, PullState.of(status, from, to, today, backEntered), statusReason,
                    fromProtocol, backEntered, pulledOn, pulledBy, pulledOutOfWindow);
        }
    }

    private static final String TP_COLUMNS = """
            id, version, seq, COALESCE(label, '') AS label, value, unit, calculated_date, scheduled_date,
            date_rule_applied, window_days_before, window_days_after, units_planned, status, status_reason,
            protocol_timepoint_id IS NOT NULL AS from_protocol, back_entered, pulled_on, pulled_out_of_window,
            (SELECT COALESCE(u.display_name, u.username) FROM app.app_user u
              WHERE u.tenant_id = study_timepoint.tenant_id AND u.id = study_timepoint.pulled_by) AS pulled_by_name""";

    private static final RowMapper<Tp> TP = (rs, _) -> new Tp(rs.getObject("id", UUID.class), rs.getLong("version"),
            rs.getInt("seq"), rs.getString("label"), rs.getBigDecimal("value").longValue(), rs.getString("unit"),
            rs.getObject("calculated_date", LocalDate.class), rs.getObject("scheduled_date", LocalDate.class),
            rs.getString("date_rule_applied"), rs.getInt("window_days_before"), rs.getInt("window_days_after"),
            rs.getInt("units_planned"), rs.getString("status"), rs.getString("status_reason"),
            rs.getBoolean("from_protocol"), rs.getBoolean("back_entered"), rs.getObject("pulled_on", LocalDate.class),
            rs.getString("pulled_by_name"), rs.getString("pulled_out_of_window"));

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final SchedulingSettings settings;
    private final AuditService audit;
    private final Access access;
    private final ApplicationEventPublisher events;

    ScheduleService(JdbcClient jdbc, StudyService studies, SchedulingSettings settings, AuditService audit,
                    Access access, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.settings = settings;
        this.audit = audit;
        this.access = access;
        this.events = events;
    }

    @RequirePermission("schedule.view")
    @Transactional(readOnly = true)
    public StudySchedule schedule(UUID studyId) {
        StudyDetails study = studies.get(studyId);      // 404 when not visible
        LocalDate today = today(study.study().siteId());
        List<StudyTimepointView> timepoints = timepoints(studyId).stream().map(t -> t.view(today)).toList();
        return new StudySchedule(studyId, study.scheduleAlgorithm(), today, timepoints);
    }

    /**
     * Moves one pull date (BR-034). The new date must be today or later, after the on-stability date, and keep the
     * time points in order (strictly between the neighbouring pull dates). The calendar date stays as calculated.
     */
    @RequirePermission("schedule.change_date")
    @Transactional
    public StudySchedule changeDate(UUID timepointId, long expectedVersion, @Nullable LocalDate pullDate,
                                    @Nullable String reason) {
        UUID studyId = studyOf(timepointId);
        StudySummary study = changeable(studyId);
        Tp tp = locked(timepointId, expectedVersion);
        String why = reason(reason);
        if (pullDate == null) {
            throw invalid("pullDate", "REQUIRED", null);
        }
        if (!tp.status().equals("SCHEDULED")) {
            throw ApiException.invalidState(tp.status(), "CHANGE_DATE");
        }
        if (pullDate.equals(tp.pullDate())) {
            throw invalid("pullDate", "UNCHANGED", "that is already the pull date");
        }
        LocalDate today = today(study.siteId());
        if (pullDate.isBefore(today)) {
            throw invalid("pullDate", "IN_THE_PAST", "a pull can't be scheduled before today (" + today + ")");
        }
        if (pullDate.isBefore(study.onStabilityDate())) {
            throw invalid("pullDate", "ORDER", "before the on-stability date " + study.onStabilityDate());
        }
        List<Tp> live = active(timepoints(studyId));
        int i = indexOf(live, timepointId);
        if (i > 0 && !pullDate.isAfter(live.get(i - 1).pullDate())) {
            throw invalid("pullDate", "ORDER", "must be after " + live.get(i - 1).label() + " ("
                    + live.get(i - 1).pullDate() + ")");
        }
        if (i >= 0 && i < live.size() - 1 && !pullDate.isBefore(live.get(i + 1).pullDate())) {
            throw invalid("pullDate", "ORDER", "must be before " + live.get(i + 1).label() + " ("
                    + live.get(i + 1).pullDate() + ")");
        }
        audit.open("schedule.change_date");
        record(study, why, List.of(
                new FieldChange("tp." + tp.label() + ".pullDate", tp.pullDate().toString(), pullDate.toString()),
                new FieldChange("tp." + tp.label() + ".ruleApplied", tp.ruleApplied(), MANUAL)));
        int n = jdbc.sql("""
                UPDATE app.study_timepoint SET scheduled_date = ?, date_rule_applied = ?, status_reason = ?,
                       version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ? AND version = ?
                """)
            .params(pullDate, MANUAL, why, CurrentUserHolder.require().userId(), timepointId, expectedVersion)
            .update();
        if (n != 1) {
            throw ApiException.versionConflict();
        }
        return schedule(studyId);
    }

    /**
     * Adds a time point to this study only (URS-SCH-003): its pull date follows today's site rules like any other
     * (BR-029 decision, docs/delivery/s2-pull-dates.md) and must not be in the past.
     */
    @RequirePermission("schedule.change_date")
    @Transactional
    public StudySchedule addTimepoint(UUID studyId, @Nullable Long value, @Nullable String unit,
                                      @Nullable String label, @Nullable Integer unitsPlanned,
                                      @Nullable String reason) {
        StudySummary study = changeable(studyId);
        String why = reason(reason);
        List<FieldError> errors = new ArrayList<>();
        String u = unit == null ? null : unit.trim().toUpperCase(Locale.ROOT);
        if (value == null || value < 0 || value > PullDateCalculator.MAX_VALUE) {
            errors.add(new FieldError("value", value == null ? "REQUIRED" : "OUT_OF_RANGE", "0.."
                    + PullDateCalculator.MAX_VALUE));
        }
        if (u == null || !List.of("DAY", "WEEK", "MONTH").contains(u)) {
            errors.add(new FieldError("unit", "INVALID_VALUE", "DAY, WEEK or MONTH"));
        }
        int units = unitsPlanned == null ? 0 : unitsPlanned;
        if (units < 0 || units > 10_000) {
            errors.add(new FieldError("unitsPlanned", "OUT_OF_RANGE", "0..10000"));
        }
        String name = label == null || label.isBlank() ? null : label.trim();
        if (name != null && name.length() > 20) {
            errors.add(new FieldError("label", "TOO_LONG", "at most 20 characters"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.invalid(errors);
        }
        long v = Objects.requireNonNull(value);
        String unitCode = Objects.requireNonNull(u);
        List<Tp> live = active(timepoints(studyId));
        if (live.stream().anyMatch(t -> t.value() == v && t.unit().equals(unitCode))) {
            throw invalid("value", "DUPLICATE", "this study already has that time point");
        }
        SchedulingRules rules = settings.forSite(study.siteId());
        PullDate date;
        try {
            date = PullDateCalculator.calculate(study.onStabilityDate(), v, unitCode, rules);
        } catch (IllegalArgumentException e) {
            throw invalid("value", "NOT_SCHEDULABLE", e.getMessage());
        }
        LocalDate today = today(study.siteId());
        if (date.scheduledDate().isBefore(today)) {
            throw invalid("value", "IN_THE_PAST", "its pull date " + date.scheduledDate() + " has passed");
        }
        String tpLabel = name != null ? name : v == 0 ? "Initial" : v + unitCode.substring(0, 1);
        if (live.stream().anyMatch(t -> t.label().equalsIgnoreCase(tpLabel))) {
            throw invalid("label", "DUPLICATE", "another time point is called " + tpLabel);
        }
        int window = settings.windowDays(study.siteId());
        UUID id = UUID.randomUUID();
        audit.open("schedule.add_timepoint");
        List<FieldChange> changes = new ArrayList<>();
        changes.add(new FieldChange("tp." + tpLabel + ".pullDate", null, date.scheduledDate().toString()));
        changes.add(new FieldChange("tp." + tpLabel + ".unitsPlanned", null, (long) units));
        record(study, why, changes);
        int maxSeq = jdbc.sql("SELECT COALESCE(max(seq), -1) FROM app.study_timepoint WHERE study_id = ?"
                        + " AND deleted_at IS NULL")
                .param(studyId).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO app.study_timepoint (tenant_id, id, created_by, study_id, protocol_timepoint_id, seq, value,
                                                 unit, label, calculated_date, scheduled_date, date_rule_applied,
                                                 window_days_before, window_days_after, units_planned, status_reason)
                VALUES (app.current_tenant(), ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
            // as a list: date_rule_applied may be NULL (JdbcClient's varargs are declared non-null)
            .params(Arrays.asList(id, CurrentUserHolder.require().userId(), studyId, maxSeq + 1, v, unitCode, tpLabel,
                    date.calculatedDate(), date.scheduledDate(), date.ruleApplied(), window, window, units, why))
            .update();
        renumber(studyId);
        events.publishEvent(new ScheduleChanged(studyId));
        return schedule(studyId);
    }

    /** Cancels a SCHEDULED time point: it stays in the schedule as CANCELLED with the reason. */
    @RequirePermission("schedule.change_date")
    @Transactional
    public StudySchedule cancel(UUID timepointId, long expectedVersion, @Nullable String reason) {
        UUID studyId = studyOf(timepointId);
        StudySummary study = changeable(studyId);
        Tp tp = locked(timepointId, expectedVersion);
        String why = reason(reason);
        if (!tp.status().equals("SCHEDULED")) {
            throw ApiException.invalidState(tp.status(), "CANCEL");
        }
        audit.open("schedule.cancel_timepoint");
        record(study, why, List.of(new FieldChange("tp." + tp.label() + ".status", tp.status(), "CANCELLED")));
        int n = jdbc.sql("""
                UPDATE app.study_timepoint SET status = 'CANCELLED', status_reason = ?, version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ? AND version = ?
                """)
            .params(why, CurrentUserHolder.require().userId(), timepointId, expectedVersion)
            .update();
        if (n != 1) {
            throw ApiException.versionConflict();
        }
        events.publishEvent(new StudyProgressChanged(studyId, null));   // it may have been the last open one
        return schedule(studyId);
    }

    // ------------------------------------------------------------------ helpers

    /** The study must be visible, APPROVED, and the user may change schedules at its site. */
    private StudySummary changeable(UUID studyId) {
        StudySummary study = studies.get(studyId).study();
        access.requireAt("schedule.change_date", study.siteId());
        if (!study.status().equals("APPROVED")) {
            throw ApiException.invalidState(study.status(), "CHANGE_SCHEDULE");
        }
        return study;
    }

    private void record(StudySummary study, String reason, List<FieldChange> changes) {
        CurrentUser me = CurrentUserHolder.require();
        // the study is APPROVED (locked), so the audit trail requires the reason (ReasonPolicy)
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft("SCHEDULE_CHANGE", "STUDY", study.id(), null, study.studyCode(), study.siteId(),
                        changes, study.status(), reason, null));
    }

    /** Sequence numbers follow the calendar dates again after an insert; two steps keep them unique throughout. */
    private void renumber(UUID studyId) {
        jdbc.sql("UPDATE app.study_timepoint SET seq = seq + 100000 WHERE study_id = ? AND deleted_at IS NULL")
                .param(studyId).update();
        jdbc.sql("""
                UPDATE app.study_timepoint t SET seq = r.rn - 1
                  FROM (SELECT id, row_number() OVER (ORDER BY calculated_date, scheduled_date, value, id) AS rn
                          FROM app.study_timepoint WHERE study_id = ? AND deleted_at IS NULL) r
                 WHERE t.id = r.id
                """)
            .param(studyId).update();
    }

    private List<Tp> timepoints(UUID studyId) {
        return jdbc.sql("SELECT " + TP_COLUMNS + " FROM app.study_timepoint WHERE study_id = ? AND deleted_at IS NULL"
                        + " ORDER BY seq")
                .param(studyId).query(TP).list();
    }

    private static List<Tp> active(List<Tp> all) {
        return all.stream().filter(t -> !t.status().equals("CANCELLED")).toList();
    }

    private static int indexOf(List<Tp> list, UUID id) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private UUID studyOf(UUID timepointId) {
        return jdbc.sql("SELECT study_id FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL")
                .param(timepointId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Time point"));
    }

    private Tp locked(UUID timepointId, long expectedVersion) {
        Tp tp = jdbc.sql("SELECT " + TP_COLUMNS + " FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL"
                        + " FOR UPDATE")
                .param(timepointId).query(TP).optional()
                .orElseThrow(() -> ApiException.notFound("Time point"));
        if (tp.version() != expectedVersion) {
            throw ApiException.versionConflict();
        }
        return tp;
    }

    /** Today's calendar date at the site (ADR 0012): pulls are due on site dates, not UTC dates. */
    private LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
    }

    private static String reason(@Nullable String reason) {
        String r = reason == null ? "" : reason.trim();
        if (r.isEmpty()) {
            throw invalid("reason", "REQUIRED", "a reason is required for a schedule change");
        }
        if (r.length() > MAX_REASON) {
            throw invalid("reason", "TOO_LONG", "at most " + MAX_REASON + " characters");
        }
        return r;
    }

    private static ApiException invalid(String field, String code, @Nullable String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
