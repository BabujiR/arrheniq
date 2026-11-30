package com.arrheniq.results;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.esign.ApprovalLevel;
import com.arrheniq.kernel.security.Access;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.notification.Notice;
import com.arrheniq.notification.Notifications;
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Results entry (URS-RES-002/003/004; eSTAR data entry, BR-040..042, BR-046): the tests of a time point in testing
 * with their specification (unit, replicates, decimals, limits) and what was entered; saving a draft (replicates,
 * analyst, test date, reference; the server parses every value and calculates the reportable result); submitting
 * it for review; or recording that a test wasn't performed, with a reason. Every save is audited field by field
 * on the study. Submitted results are changed only after review sends them back (S4.5).
 *
 * <p>Every save evaluates the OOS, alert and OOT flags ({@link ResultFlags}) and stores them with the result,
 * replicate flags included; OOT compares with the latest earlier time point of the study that has a numeric result
 * of the same test. Submitting an OOS or OOT result notifies the users who manage investigations at the site
 * (URS-OOT-004), who can link the result to an investigation.
 */
@Service
public class ResultEntryService {

    private static final int MAX_TEXT = 1000;

    /** A replicate as stored and shown. */
    public record Replicate(int no, String raw, String display, @Nullable BigDecimal number,
                            @Nullable String qualifier, boolean oos) { }

    /** One test of a time point: its specification and its result. */
    public record TestResult(UUID id, long version, UUID specTestId, String testName, String format,
                             @Nullable String unit, int replicatesRequired, @Nullable Integer decimals,
                             @Nullable BigDecimal lowerLimit, @Nullable BigDecimal upperLimit,
                             @Nullable String textLimit, @Nullable BigDecimal alertLower,
                             @Nullable BigDecimal alertUpper, String status, List<Replicate> replicates,
                             @Nullable String reportable, @Nullable BigDecimal reportableNumeric, boolean mixed,
                             @Nullable UUID analystId, @Nullable String analystName, @Nullable LocalDate testDate,
                             @Nullable String reference, @Nullable String notTestedReason,
                             @Nullable OffsetDateTime submittedAt, boolean oos, boolean alert, boolean oot,
                             @Nullable String flagReason, @Nullable BigDecimal ootPrevious,
                             @Nullable BigDecimal ootChangePct, @Nullable String investigationRef,
                             Review review) { }

    /**
     * Where a result stands in review (S4.5). {@code stage}: ENTRY, AWAITING_REVIEW (level 1), AWAITING_APPROVAL
     * (final), APPROVED (locked) or REJECTED. {@code exceptions}: what the reviewer should look at (URS-REV-002):
     * OOS, OOT, ALERT, MIXED, NOT_TESTED, EDITED (a replicate changed after it was first entered),
     * REJECTED_BEFORE, REOPENED.
     */
    public record Review(String stage, @Nullable String l1By, @Nullable OffsetDateTime l1At,
                         @Nullable String approvedBy, @Nullable OffsetDateTime approvedAt,
                         @Nullable String rejectedBy, @Nullable OffsetDateTime rejectedAt,
                         @Nullable String rejectedReason, int reopenCount, @Nullable String reopenReason,
                         List<String> exceptions) { }

    /**
     * A time point's results. {@code editable}: in testing and the user may enter results at the site.
     * {@code timepointVersion}: what review signatures sign. {@code approvalLevel}: SINGLE or DOUBLE.
     * {@code exceptions}: time point exceptions for the reviewer: PULLED_EARLY, PULLED_LATE, BACK_ENTRY,
     * TESTING_LATE. {@code canReview} / {@code canApprove} / {@code canReopen}: the user's review permissions at
     * the site (level 1, final, edit approved).
     */
    public record TimepointResults(UUID timepointId, long timepointVersion, UUID studyId, String studyCode,
                                   String productCode, String lotNumber, String conditionLabel, String label,
                                   String status, @Nullable LocalDate pulledOn, @Nullable LocalDate testingStartedOn,
                                   @Nullable LocalDate testingCompletedOn, LocalDate siteToday,
                                   boolean referenceRequired, boolean editable, String approvalLevel,
                                   List<String> exceptions, boolean canReview, boolean canApprove,
                                   boolean canReopen, List<TestResult> results) { }

    /** A draft: replicate inputs as typed (blank = empty), analyst (default me), test date and reference. */
    public record Draft(@Nullable Long expectedVersion, @Nullable List<@Nullable String> replicates,
                        @Nullable UUID analystUserId, @Nullable LocalDate testDate, @Nullable String reference) { }

    private record Row(UUID id, long version, UUID timepointId, UUID studyId, String format, int replicates,
                       @Nullable Integer decimals, String status, @Nullable UUID analyst,
                       @Nullable LocalDate testDate, @Nullable String reference, @Nullable String display,
                       String testName, String flags) { }


    private final JdbcClient jdbc;
    private final StudyService studies;
    private final AuditService audit;
    private final Access access;
    private final Notifications notifications;
    private final ResultRules rules;
    private final ReviewNotices reviewNotices;

    ResultEntryService(JdbcClient jdbc, StudyService studies, AuditService audit, Access access,
                       Notifications notifications, ResultRules rules, ReviewNotices reviewNotices) {
        this.rules = rules;
        this.reviewNotices = reviewNotices;
        this.jdbc = jdbc;
        this.studies = studies;
        this.audit = audit;
        this.access = access;
        this.notifications = notifications;
    }

    @RequirePermission("result.view")
    @Transactional(readOnly = true)
    public TimepointResults timepoint(UUID timepointId) {
        record Tp(UUID studyId, long version, String label, String status, @Nullable LocalDate pulledOn,
                  @Nullable LocalDate startedOn, @Nullable LocalDate completedOn, @Nullable String outOfWindow,
                  boolean backEntry, int testingDays) { }
        Tp tp = jdbc.sql("""
                SELECT t.study_id, t.version, COALESCE(t.label, '') AS label, t.status, t.pulled_on,
                       t.testing_started_on, t.testing_completed_on, t.pulled_out_of_window,
                       t.back_entered OR s.back_entry AS back_entry,
                       COALESCE((SELECT CAST(ts.value #>> '{}' AS int) FROM app.tenant_setting ts
                                  WHERE ts.setting_key = 'notify.days_after_pull_not_started'
                                    AND ts.deleted_at IS NULL AND (ts.site_id IS NULL OR ts.site_id = s.site_id)
                                  ORDER BY ts.site_id NULLS LAST LIMIT 1), 3) AS testing_days
                  FROM app.study_timepoint t
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                 WHERE t.id = ? AND t.deleted_at IS NULL
                """)
            .param(timepointId)
            .query((rs, _) -> new Tp(rs.getObject("study_id", UUID.class), rs.getLong("version"),
                    rs.getString("label"), rs.getString("status"), rs.getObject("pulled_on", LocalDate.class),
                    rs.getObject("testing_started_on", LocalDate.class),
                    rs.getObject("testing_completed_on", LocalDate.class), rs.getString("pulled_out_of_window"),
                    rs.getBoolean("back_entry"), rs.getInt("testing_days")))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Time point"));
        StudySummary s = studies.get(tp.studyId()).study();         // 404 when not visible
        access.requireAt("result.view", s.siteId());
        ApprovalLevel level = rules.approvalLevel(s.siteId());
        Map<UUID, List<Replicate>> replicates = new HashMap<>();
        jdbc.sql("""
                SELECT r.test_result_id, r.replicate_no, r.raw_input, r.numeric_value, r.qualifier, r.text_value,
                       r.oos
                  FROM app.result_replicate r
                  JOIN app.test_result t ON t.tenant_id = r.tenant_id AND t.id = r.test_result_id
                 WHERE t.study_timepoint_id = ? AND r.deleted_at IS NULL
                 ORDER BY r.replicate_no
                """)
            .param(timepointId)
            .query(rs -> {
                ResultValue v = new ResultValue(rs.getBigDecimal("numeric_value"), rs.getString("qualifier"),
                        rs.getString("text_value"), Objects.requireNonNullElse(rs.getString("raw_input"), ""));
                replicates.computeIfAbsent(rs.getObject("test_result_id", UUID.class), _ -> new ArrayList<>())
                        .add(new Replicate(rs.getInt("replicate_no"), v.raw(), v.display(), v.number(),
                                v.qualifier(), rs.getBoolean("oos")));
            });
        List<TestResult> results = jdbc.sql("""
                SELECT r.id, r.version, st.id AS spec_test_id, st.display_name, st.results_format, st.unit_code,
                       st.replicates, st.decimals, st.lower_limit, st.upper_limit, st.text_limit, st.alert_lower,
                       st.alert_upper, r.status, r.reportable_display, r.reportable_numeric, r.mixed,
                       r.analyst_user_id, COALESCE(u.display_name, u.username) AS analyst_name, r.test_date,
                       r.reference, r.not_tested_reason, r.submitted_at, r.oos, r.alert, r.oot, r.flag_reason,
                       r.oot_previous, r.oot_change_pct, r.investigation_ref, r.l1_at, r.approved_at,
                       r.rejected_at, r.rejected_at IS NOT NULL AS was_rejected, r.rejected_reason,
                       r.reopen_count, r.reopen_reason,
                       COALESCE(l1.display_name, l1.username) AS l1_name,
                       COALESCE(ap.display_name, ap.username) AS approved_name,
                       COALESCE(rj.display_name, rj.username) AS rejected_name,
                       EXISTS (SELECT 1 FROM app.result_replicate x
                                WHERE x.tenant_id = r.tenant_id AND x.test_result_id = r.id
                                  AND (x.version > 0 OR x.deleted_at IS NOT NULL)) AS edited
                  FROM app.test_result r
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                  LEFT JOIN app.app_user u ON u.tenant_id = r.tenant_id AND u.id = r.analyst_user_id
                  LEFT JOIN app.app_user l1 ON l1.tenant_id = r.tenant_id AND l1.id = r.l1_by
                  LEFT JOIN app.app_user ap ON ap.tenant_id = r.tenant_id AND ap.id = r.approved_by
                  LEFT JOIN app.app_user rj ON rj.tenant_id = r.tenant_id AND rj.id = r.rejected_by
                 WHERE r.study_timepoint_id = ? AND r.deleted_at IS NULL AND r.required
                 ORDER BY st.sort_order, st.display_name
                """)
            .param(timepointId)
            .query((rs, _) -> {
                UUID id = rs.getObject("id", UUID.class);
                String status = rs.getString("status");
                OffsetDateTime l1At = rs.getObject("l1_at", OffsetDateTime.class);
                OffsetDateTime approvedAt = rs.getObject("approved_at", OffsetDateTime.class);
                OffsetDateTime rejectedAt = rs.getObject("rejected_at", OffsetDateTime.class);
                int reopened = rs.getInt("reopen_count");
                List<String> exceptions = new ArrayList<>();
                for (String flag : List.of("oos", "oot", "alert", "mixed", "edited")) {
                    if (rs.getBoolean(flag)) {
                        exceptions.add(flag.toUpperCase(Locale.ROOT));
                    }
                }
                if (status.equals("NOT_TESTED")) {
                    exceptions.add("NOT_TESTED");
                }
                if (rs.getBoolean("was_rejected") && !status.equals("REJECTED")) {
                    exceptions.add("REJECTED_BEFORE");
                }
                if (reopened > 0) {
                    exceptions.add("REOPENED");
                }
                Review review = new Review(ResultRules.stage(status, l1At, approvedAt, level),
                        rs.getString("l1_name"), l1At, rs.getString("approved_name"), approvedAt,
                        rs.getString("rejected_name"), rejectedAt, rs.getString("rejected_reason"), reopened,
                        rs.getString("reopen_reason"), exceptions);
                return new TestResult(id, rs.getLong("version"), rs.getObject("spec_test_id", UUID.class),
                        rs.getString("display_name"), rs.getString("results_format"), rs.getString("unit_code"),
                        rs.getInt("replicates"), rs.getObject("decimals", Integer.class),
                        rs.getBigDecimal("lower_limit"), rs.getBigDecimal("upper_limit"), rs.getString("text_limit"),
                        rs.getBigDecimal("alert_lower"), rs.getBigDecimal("alert_upper"),
                        rs.getString("status"), replicates.getOrDefault(id, List.of()),
                        rs.getString("reportable_display"), rs.getBigDecimal("reportable_numeric"),
                        rs.getBoolean("mixed"), rs.getObject("analyst_user_id", UUID.class),
                        rs.getString("analyst_name"), rs.getObject("test_date", LocalDate.class),
                        rs.getString("reference"), rs.getString("not_tested_reason"),
                        rs.getObject("submitted_at", OffsetDateTime.class), rs.getBoolean("oos"),
                        rs.getBoolean("alert"), rs.getBoolean("oot"), rs.getString("flag_reason"),
                        rs.getBigDecimal("oot_previous"), rs.getBigDecimal("oot_change_pct"),
                        rs.getString("investigation_ref"), review);
            })
            .list();
        boolean editable = tp.status().equals("IN_TESTING") && s.status().equals("APPROVED")
                && access.hasAt("result.enter", s.siteId());
        List<String> exceptions = new ArrayList<>();
        String outOfWindow = tp.outOfWindow();
        if (outOfWindow != null) {
            exceptions.add("PULLED_" + outOfWindow);
        }
        if (tp.backEntry()) {
            exceptions.add("BACK_ENTRY");
        }
        LocalDate pulledOn = tp.pulledOn();
        LocalDate startedOn = tp.startedOn();
        if (pulledOn != null && startedOn != null && startedOn.isAfter(pulledOn.plusDays(tp.testingDays()))) {
            exceptions.add("TESTING_LATE");
        }
        return new TimepointResults(timepointId, tp.version(), s.id(), s.studyCode(), s.productCode(),
                s.lotNumber(), s.conditionLabel(), tp.label(), tp.status(), pulledOn, startedOn, tp.completedOn(),
                rules.today(s.siteId()), rules.referenceRequired(s.siteId()), editable, level.name(), exceptions,
                level == ApprovalLevel.DOUBLE && access.hasAt("result.approve.l1", s.siteId()),
                access.hasAt("result.approve.final", s.siteId()), access.hasAt("result.edit_approved", s.siteId()),
                results);
    }

    /** Saves a draft: replicates parsed and stored, the reportable value calculated (IN_PROGRESS). */
    @RequirePermission("result.enter")
    @Transactional
    public TimepointResults save(UUID resultId, Draft in) {
        return timepoint(saveDraft(resultId, in, null));
    }

    /**
     * Saves a draft from an import (S4.4), exactly as {@link #save} does; the audit event's reason names the import.
     * The importer must also enter results at the result's site.
     */
    @RequirePermission("result.import")
    @Transactional
    public void saveImported(UUID resultId, Draft in, String source) {
        saveDraft(resultId, in, source);
    }

    /** Saves the draft and returns its time point. */
    private UUID saveDraft(UUID resultId, Draft in, @Nullable String source) {
        Row r = lockedEditable(resultId, in.expectedVersion());
        List<@Nullable String> given = in.replicates();
        List<@Nullable String> inputs = given == null ? List.of() : given;
        if (inputs.size() > r.replicates()) {
            throw invalid("replicates", "TOO_MANY", r.testName() + " has " + r.replicates() + " replicates");
        }
        List<FieldError> errors = new ArrayList<>();
        Map<Integer, ResultValue> values = new HashMap<>();
        for (int i = 0; i < inputs.size(); i++) {
            String raw = inputs.get(i);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            if (raw.length() > 200) {
                errors.add(new FieldError("replicates[" + i + "]", "TOO_LONG", "at most 200 characters"));
                continue;
            }
            try {
                values.put(i + 1, r.format().equals("TEXT") ? ResultValue.text(raw) : ResultValue.numeric(raw));
            } catch (IllegalArgumentException e) {
                errors.add(new FieldError("replicates[" + i + "]", "INVALID_VALUE", e.getMessage()));
            }
        }
        String reference = trim(in.reference());
        if (reference != null && reference.length() > MAX_TEXT) {
            errors.add(new FieldError("reference", "TOO_LONG", "at most " + MAX_TEXT + " characters"));
        }
        StudySummary s = studies.get(r.studyId()).study();
        LocalDate testDate = in.testDate();
        if (testDate != null && testDate.isAfter(rules.today(s.siteId()))) {
            errors.add(new FieldError("testDate", "IN_THE_FUTURE", "can't be after today at the site"));
        }
        UUID me = CurrentUserHolder.require().userId();
        UUID chosen = in.analystUserId();
        UUID analyst = chosen == null ? me : chosen;
        if (!analyst.equals(me) && rules.cannotEnter(analyst, s.siteId())) {
            errors.add(new FieldError("analystUserId", "NOT_ALLOWED",
                    "the analyst must enter results at this site"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.invalid(errors);
        }

        List<ResultValue> ordered = values.keySet().stream().sorted().map(values::get).toList();
        Reportable reportable = ordered.isEmpty() ? null : r.format().equals("TEXT") ? Reportable.text(ordered)
                : Reportable.numeric(ordered, r.decimals());
        Map<Integer, String> before = replicatesOf(resultId);
        ResultFlags.Flags flags = ResultFlags.Flags.NONE;
        if (reportable != null && r.format().equals("NUMERIC")) {
            flags = rules.flags(resultId, r.studyId(), reportable, ordered);
        }
        Map<Integer, Boolean> replicateOos = new HashMap<>();
        List<Integer> numbers = values.keySet().stream().sorted().toList();
        for (int i = 0; i < flags.replicateOos().size(); i++) {
            replicateOos.put(numbers.get(i), flags.replicateOos().get(i));
        }

        audit.open("result.save");
        List<FieldChange> changes = new ArrayList<>();
        for (int no = 1; no <= r.replicates(); no++) {
            ResultValue v = values.get(no);
            String old = before.get(no);
            String now = v == null ? null : v.raw();
            if (Objects.equals(old, now)) {
                continue;
            }
            changes.add(new FieldChange(r.testName() + ".replicate" + no, old, now));
            if (v == null) {
                jdbc.sql("""
                        UPDATE app.result_replicate SET deleted_at = clock_timestamp(), deleted_by = ?,
                               delete_reason = 'cleared before submission', version = version + 1
                         WHERE test_result_id = ? AND replicate_no = ? AND deleted_at IS NULL
                        """).params(me, resultId, no).update();
            } else {
                jdbc.sql("""
                        INSERT INTO app.result_replicate (tenant_id, id, created_by, test_result_id, replicate_no,
                                                          numeric_value, qualifier, text_value, raw_input)
                        VALUES (app.current_tenant(), ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (tenant_id, test_result_id, replicate_no) DO UPDATE
                           SET numeric_value = EXCLUDED.numeric_value, qualifier = EXCLUDED.qualifier,
                               text_value = EXCLUDED.text_value, raw_input = EXCLUDED.raw_input,
                               deleted_at = NULL, deleted_by = NULL, delete_reason = NULL,
                               version = app.result_replicate.version + 1, updated_at = clock_timestamp(),
                               updated_by = EXCLUDED.created_by
                        """)
                    .params(Arrays.asList(UUID.randomUUID(), me, resultId, no, v.number(), v.qualifier(), v.text(),
                            v.raw()))
                    .update();
            }
        }
        String display = reportable == null ? null : reportable.display();
        if (!Objects.equals(display, r.display())) {
            changes.add(new FieldChange(r.testName() + ".reportable", r.display(), display));
        }
        String flagText = flagText(flags.oos(), flags.alert(), flags.oot());
        if (!flagText.equals(r.flags())) {
            changes.add(new FieldChange(r.testName() + ".flags", r.flags(), flagText));
        }
        if (!Objects.equals(analyst, r.analyst())) {
            changes.add(new FieldChange(r.testName() + ".analyst", text(r.analyst()), analyst.toString()));
        }
        if (!Objects.equals(testDate, r.testDate())) {
            changes.add(new FieldChange(r.testName() + ".testDate", text(r.testDate()), text(testDate)));
        }
        if (!Objects.equals(reference, r.reference())) {
            changes.add(new FieldChange(r.testName() + ".reference", r.reference(), reference));
        }
        jdbc.sql("""
                UPDATE app.test_result SET status = 'IN_PROGRESS', reportable_numeric = ?,
                       reportable_qualifier = ?,
                       reportable_text = ?, reportable_display = ?, reportable_algorithm = ?, mixed = ?,
                       analyst_user_id = ?, test_date = ?, reference = ?, entered_by = ?, oos = ?, alert = ?,
                       oot = ?, oot_method = ?, flag_reason = ?, oot_previous = ?, oot_change_pct = ?,
                       version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ? AND version = ?
                """)
            .params(Arrays.asList(reportable == null ? null : reportable.numeric(),
                    reportable == null ? null : reportable.qualifier(), reportable == null ? null : reportable.text(),
                    display, reportable == null ? null : Reportable.ALGORITHM,
                    reportable != null && reportable.mixed(), analyst, testDate, reference, me, flags.oos(),
                    flags.alert(), flags.oot(), flags.changePct() == null ? null : ResultFlags.OOT_METHOD,
                    flags.reason(), flags.previous(), flags.changePct(), me, resultId, r.version()))
            .update();
        jdbc.sql("""
                UPDATE app.result_replicate SET oos = COALESCE((CAST(? AS jsonb) ->> CAST(replicate_no AS text))::boolean, false),
                       version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                 WHERE test_result_id = ? AND deleted_at IS NULL
                   AND oos IS DISTINCT FROM COALESCE((CAST(? AS jsonb) ->> CAST(replicate_no AS text))::boolean, false)
                """)
            .params(json(replicateOos), me, resultId, json(replicateOos))
            .update();
        if (!changes.isEmpty()) {
            record(s, "RESULT_SAVE", source, changes);
        }
        return r.timepointId();
    }

    /** Submits a complete draft for review (SUBMITTED): all replicates, analyst, test date, reference if required. */
    @RequirePermission("result.enter")
    @Transactional
    public TimepointResults submit(UUID resultId, @Nullable Long expectedVersion) {
        Row r = lockedEditable(resultId, expectedVersion);
        StudySummary s = studies.get(r.studyId()).study();
        List<FieldError> errors = new ArrayList<>();
        int entered = replicatesOf(resultId).size();
        if (entered < r.replicates()) {
            errors.add(new FieldError("replicates", "INCOMPLETE", r.testName() + ": " + entered + " of "
                    + r.replicates() + " replicates entered"));
        }
        if (r.analyst() == null) {
            errors.add(new FieldError("analystUserId", "REQUIRED", "the analyst"));
        }
        if (r.testDate() == null) {
            errors.add(new FieldError("testDate", "REQUIRED", "the test date"));
        }
        if (r.reference() == null && rules.referenceRequired(s.siteId())) {
            errors.add(new FieldError("reference", "REQUIRED", "the reference (notebook, LIMS or CDS id)"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.invalid(errors);
        }
        audit.open("result.submit");
        setStatus(r, "SUBMITTED", "submitted_at = clock_timestamp(),", null);
        record(s, "RESULT_SUBMIT", null, List.of(
                new FieldChange(r.testName() + ".status", r.status(), "SUBMITTED"),
                new FieldChange(r.testName() + ".reportable", null, r.display())));
        notifyFlagged(r, s);
        String label = jdbc.sql("SELECT COALESCE(label, '') FROM app.study_timepoint WHERE id = ?")
                .param(r.timepointId()).query(String.class).single();
        reviewNotices.reviewersOf(s, r.timepointId(), label, false);
        return timepoint(r.timepointId());
    }

    /**
     * Links a result to its OOS / OOT investigation (deviation, CAPA or QMS id), or changes the link with a reason
     * (URS-OOT-004). Allowed in any status but cancelled, so a result under review or approved can be linked.
     */
    @RequirePermission("investigation.manage")
    @Transactional
    public TimepointResults linkInvestigation(UUID resultId, @Nullable Long expectedVersion,
                                              @Nullable String reference, @Nullable String reason) {
        record Linked(UUID timepointId, UUID studyId, long version, String status, String testName,
                      @Nullable String ref) { }
        Linked l = jdbc.sql("""
                SELECT r.study_timepoint_id, t.study_id, r.version, r.status, st.display_name, r.investigation_ref
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                 WHERE r.id = ? AND r.deleted_at IS NULL
                   FOR UPDATE OF r
                """)
            .param(resultId)
            .query((rs, _) -> new Linked(rs.getObject("study_timepoint_id", UUID.class),
                    rs.getObject("study_id", UUID.class), rs.getLong("version"), rs.getString("status"),
                    rs.getString("display_name"), rs.getString("investigation_ref")))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Result"));
        StudySummary s = studies.get(l.studyId()).study();           // 404 when not visible
        access.requireAt("investigation.manage", s.siteId());
        if (l.status().equals("CANCELLED")) {
            throw ApiException.invalidState(l.status(), "LINK_INVESTIGATION");
        }
        if (expectedVersion == null || expectedVersion != l.version()) {
            throw ApiException.versionConflict();
        }
        String ref = trim(reference);
        if (ref == null) {
            throw invalid("reference", "REQUIRED", "the investigation (deviation, CAPA or QMS id)");
        }
        if (ref.length() > 200) {
            throw invalid("reference", "TOO_LONG", "at most 200 characters");
        }
        String why = trim(reason);
        if (l.ref() != null && why == null) {
            throw invalid("reason", "REQUIRED", "why the linked investigation changes");
        }
        if (ref.equals(l.ref())) {
            return timepoint(l.timepointId());
        }
        audit.open("result.investigation");
        UUID me = CurrentUserHolder.require().userId();
        jdbc.sql("""
                UPDATE app.test_result SET investigation_ref = ?, version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ?
                """)
            .params(ref, me, resultId).update();
        record(s, "RESULT_INVESTIGATION_LINK", why, List.of(
                new FieldChange(l.testName() + ".investigation", l.ref(), ref)));
        return timepoint(l.timepointId());
    }

    /** Records that a test wasn't performed (NOT_TESTED), with the reason; it goes to review like a result. */
    @RequirePermission("result.enter")
    @Transactional
    public TimepointResults notTested(UUID resultId, @Nullable Long expectedVersion, @Nullable String reason) {
        Row r = lockedEditable(resultId, expectedVersion);
        String why = trim(reason);
        if (why == null || why.length() < 3) {
            throw invalid("reason", "REQUIRED", "why the test wasn't performed");
        }
        if (why.length() > MAX_TEXT) {
            throw invalid("reason", "TOO_LONG", "at most " + MAX_TEXT + " characters");
        }
        StudySummary s = studies.get(r.studyId()).study();
        audit.open("result.not_tested");
        setStatus(r, "NOT_TESTED", "", why);
        record(s, "RESULT_NOT_TESTED", why, List.of(new FieldChange(r.testName() + ".status", r.status(),
                "NOT_TESTED")));
        return timepoint(r.timepointId());
    }

    // ------------------------------------------------------------------ helpers

    /** Tells the users who manage investigations at the site about a submitted OOS or OOT result. */
    private void notifyFlagged(Row r, StudySummary s) {
        if (!r.flags().contains("OOS") && !r.flags().contains("OOT")) {
            return;
        }
        String reason = jdbc.sql("SELECT COALESCE(flag_reason, '') FROM app.test_result WHERE id = ?").param(r.id())
                .query(String.class).optional().orElse("");
        String kind = r.flags().contains("OOS") ? "RESULT_OOS" : "RESULT_OOT";
        String label = jdbc.sql("SELECT COALESCE(label, '') FROM app.study_timepoint WHERE id = ?")
                .param(r.timepointId()).query(String.class).single();
        Notice.Builder notice = new Notice.Builder(kind, kind + ":" + r.id(),
                (kind.equals("RESULT_OOS") ? "OOS: " : "OOT: ") + s.studyCode() + " " + label + " " + r.testName(),
                s.productCode() + " lot " + s.lotNumber() + " · " + r.display() + " · " + reason,
                "/results/" + r.timepointId());
        for (UUID user : rules.holders("investigation.manage", s.siteId())) {
            notifications.raise(notice.to(user));
        }
    }


    private static String flagText(boolean oos, boolean alert, boolean oot) {
        List<String> out = new ArrayList<>();
        if (oos) {
            out.add("OOS");
        }
        if (alert) {
            out.add("ALERT");
        }
        if (oot) {
            out.add("OOT");
        }
        return out.isEmpty() ? "NONE" : String.join(",", out);
    }

    /** {"1": true, "2": false} */
    private static String json(Map<Integer, Boolean> flags) {
        StringBuilder b = new StringBuilder("{");
        flags.forEach((no, oos) -> b.append(b.length() > 1 ? "," : "").append('"').append(no).append("\":")
                .append(oos));
        return b.append('}').toString();
    }

    private void setStatus(Row r, String status, String extra, @Nullable String notTestedReason) {
        UUID me = CurrentUserHolder.require().userId();
        int n = jdbc.sql("UPDATE app.test_result SET status = ?, " + extra + " not_tested_reason = ?,"
                        + " version = version + 1, updated_at = clock_timestamp(), updated_by = ?"
                        + " WHERE id = ? AND version = ?")
                .params(Arrays.asList(status, notTestedReason, me, r.id(), r.version()))
                .update();
        if (n != 1) {
            throw ApiException.versionConflict();
        }
    }

    /** The result, locked, at its version, in a time point in testing of an approved study, entered at its site. */
    private Row lockedEditable(UUID resultId, @Nullable Long expectedVersion) {
        Row r = jdbc.sql("""
                SELECT r.id, r.version, r.study_timepoint_id, t.study_id, st.results_format, st.replicates,
                       st.decimals, r.status, r.analyst_user_id, r.test_date, r.reference, r.reportable_display,
                       st.display_name, t.status AS timepoint_status, r.oos, r.alert, r.oot
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                 WHERE r.id = ? AND r.deleted_at IS NULL
                   FOR UPDATE OF r
                """)
            .param(resultId)
            .query((rs, _) -> {
                if (!rs.getString("timepoint_status").equals("IN_TESTING")) {
                    throw ApiException.invalidState(rs.getString("timepoint_status"), "ENTER_RESULTS");
                }
                return new Row(rs.getObject("id", UUID.class), rs.getLong("version"),
                        rs.getObject("study_timepoint_id", UUID.class), rs.getObject("study_id", UUID.class),
                        rs.getString("results_format"), rs.getInt("replicates"),
                        rs.getObject("decimals", Integer.class),
                        rs.getString("status"), rs.getObject("analyst_user_id", UUID.class),
                        rs.getObject("test_date", LocalDate.class), rs.getString("reference"),
                        rs.getString("reportable_display"), rs.getString("display_name"),
                        flagText(rs.getBoolean("oos"), rs.getBoolean("alert"), rs.getBoolean("oot")));
            })
            .optional()
            .orElseThrow(() -> ApiException.notFound("Result"));
        StudySummary s = studies.get(r.studyId()).study();           // 404 when not visible
        access.requireAt("result.enter", s.siteId());
        if (!s.status().equals("APPROVED")) {
            throw ApiException.invalidState(s.status(), "ENTER_RESULTS");
        }
        if (!List.of("PLANNED", "IN_PROGRESS", "REJECTED").contains(r.status())) {
            throw ApiException.invalidState(r.status(), "ENTER_RESULTS");
        }
        if (expectedVersion == null || expectedVersion != r.version()) {
            throw ApiException.versionConflict();
        }
        return r;
    }

    /** Replicate number → raw input of the live replicates. */
    private Map<Integer, String> replicatesOf(UUID resultId) {
        Map<Integer, String> out = new HashMap<>();
        jdbc.sql("""
                SELECT replicate_no, raw_input FROM app.result_replicate
                 WHERE test_result_id = ? AND deleted_at IS NULL
                """)
                .param(resultId)
                .query(rs -> {
                    out.put(rs.getInt("replicate_no"), Objects.requireNonNullElse(rs.getString("raw_input"), ""));
                });
        return out;
    }

    private void record(StudySummary s, String action, @Nullable String reason, List<FieldChange> changes) {
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(action, "STUDY", s.id(), null, s.studyCode(), s.siteId(), changes, null, reason,
                        null));
    }

    private static @Nullable String text(@Nullable Object o) {
        return o == null ? null : o.toString();
    }

    private static @Nullable String trim(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ApiException invalid(String field, String code, String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
