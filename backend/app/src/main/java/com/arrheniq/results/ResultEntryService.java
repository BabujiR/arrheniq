package com.arrheniq.results;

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
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Results entry (URS-RES-002/003/004; eSTAR data entry, BR-040..042, BR-046): the tests of a time point in testing
 * with their specification (unit, replicates, decimals, limits) and what was entered; saving a draft (replicates,
 * analyst, test date, reference; the server parses every value and calculates the reportable result); submitting
 * it for review; or recording that a test wasn't performed, with a reason. Every save is audited field by field
 * on the study. Submitted results are changed only after review sends them back (S4.5).
 */
@Service
public class ResultEntryService {

    private static final int MAX_TEXT = 1000;

    /** A replicate as stored and shown. */
    public record Replicate(int no, String raw, String display, @Nullable BigDecimal number,
                            @Nullable String qualifier) { }

    /** One test of a time point: its specification and its result. */
    public record TestResult(UUID id, long version, UUID specTestId, String testName, String format,
                             @Nullable String unit, int replicatesRequired, @Nullable Integer decimals,
                             @Nullable BigDecimal lowerLimit, @Nullable BigDecimal upperLimit,
                             @Nullable String textLimit, String status, List<Replicate> replicates,
                             @Nullable String reportable, @Nullable BigDecimal reportableNumeric, boolean mixed,
                             @Nullable UUID analystId, @Nullable String analystName, @Nullable LocalDate testDate,
                             @Nullable String reference, @Nullable String notTestedReason,
                             @Nullable OffsetDateTime submittedAt) { }

    /** A time point's results. {@code editable}: in testing and the user may enter results at the site. */
    public record TimepointResults(UUID timepointId, UUID studyId, String studyCode, String productCode,
                                   String lotNumber, String conditionLabel, String label, String status,
                                   @Nullable LocalDate pulledOn, @Nullable LocalDate testingStartedOn,
                                   LocalDate siteToday, boolean referenceRequired, boolean editable,
                                   List<TestResult> results) { }

    /** A draft: replicate inputs as typed (blank = empty), analyst (default me), test date and reference. */
    public record Draft(@Nullable Long expectedVersion, @Nullable List<@Nullable String> replicates,
                        @Nullable UUID analystUserId, @Nullable LocalDate testDate, @Nullable String reference) { }

    private record Row(UUID id, long version, UUID timepointId, UUID studyId, String format, int replicates,
                       @Nullable Integer decimals, String status, @Nullable UUID analyst,
                       @Nullable LocalDate testDate, @Nullable String reference, @Nullable String display,
                       String testName) { }

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final AuditService audit;
    private final Access access;

    ResultEntryService(JdbcClient jdbc, StudyService studies, AuditService audit, Access access) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.audit = audit;
        this.access = access;
    }

    @RequirePermission("result.view")
    @Transactional(readOnly = true)
    public TimepointResults timepoint(UUID timepointId) {
        record Tp(UUID studyId, String label, String status, @Nullable LocalDate pulledOn,
                  @Nullable LocalDate startedOn) { }
        Tp tp = jdbc.sql("""
                SELECT study_id, COALESCE(label, '') AS label, status, pulled_on, testing_started_on
                  FROM app.study_timepoint WHERE id = ? AND deleted_at IS NULL
                """)
            .param(timepointId)
            .query((rs, _) -> new Tp(rs.getObject("study_id", UUID.class), rs.getString("label"),
                    rs.getString("status"), rs.getObject("pulled_on", LocalDate.class),
                    rs.getObject("testing_started_on", LocalDate.class)))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Time point"));
        StudySummary s = studies.get(tp.studyId()).study();         // 404 when not visible
        access.requireAt("result.view", s.siteId());
        Map<UUID, List<Replicate>> replicates = new HashMap<>();
        jdbc.sql("""
                SELECT r.test_result_id, r.replicate_no, r.raw_input, r.numeric_value, r.qualifier, r.text_value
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
                                v.qualifier()));
            });
        List<TestResult> results = jdbc.sql("""
                SELECT r.id, r.version, st.id AS spec_test_id, st.display_name, st.results_format, st.unit_code,
                       st.replicates, st.decimals, st.lower_limit, st.upper_limit, st.text_limit, r.status,
                       r.reportable_display, r.reportable_numeric, r.mixed, r.analyst_user_id,
                       COALESCE(u.display_name, u.username) AS analyst_name, r.test_date, r.reference,
                       r.not_tested_reason, r.submitted_at
                  FROM app.test_result r
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                  LEFT JOIN app.app_user u ON u.tenant_id = r.tenant_id AND u.id = r.analyst_user_id
                 WHERE r.study_timepoint_id = ? AND r.deleted_at IS NULL AND r.required
                 ORDER BY st.sort_order, st.display_name
                """)
            .param(timepointId)
            .query((rs, _) -> {
                UUID id = rs.getObject("id", UUID.class);
                return new TestResult(id, rs.getLong("version"), rs.getObject("spec_test_id", UUID.class),
                        rs.getString("display_name"), rs.getString("results_format"), rs.getString("unit_code"),
                        rs.getInt("replicates"), rs.getObject("decimals", Integer.class),
                        rs.getBigDecimal("lower_limit"), rs.getBigDecimal("upper_limit"), rs.getString("text_limit"),
                        rs.getString("status"), replicates.getOrDefault(id, List.of()),
                        rs.getString("reportable_display"), rs.getBigDecimal("reportable_numeric"),
                        rs.getBoolean("mixed"), rs.getObject("analyst_user_id", UUID.class),
                        rs.getString("analyst_name"), rs.getObject("test_date", LocalDate.class),
                        rs.getString("reference"), rs.getString("not_tested_reason"),
                        rs.getObject("submitted_at", OffsetDateTime.class));
            })
            .list();
        boolean editable = tp.status().equals("IN_TESTING") && s.status().equals("APPROVED")
                && CurrentUserHolder.require().grants().scopeOf("result.enter").includes(s.siteId());
        return new TimepointResults(timepointId, s.id(), s.studyCode(), s.productCode(), s.lotNumber(),
                s.conditionLabel(), tp.label(), tp.status(), tp.pulledOn(), tp.startedOn(), today(s.siteId()),
                referenceRequired(s.siteId()), editable, results);
    }

    /** Saves a draft: replicates parsed and stored, the reportable value calculated (IN_PROGRESS). */
    @RequirePermission("result.enter")
    @Transactional
    public TimepointResults save(UUID resultId, Draft in) {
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
        if (testDate != null && testDate.isAfter(today(s.siteId()))) {
            errors.add(new FieldError("testDate", "IN_THE_FUTURE", "can't be after today at the site"));
        }
        UUID me = CurrentUserHolder.require().userId();
        UUID chosen = in.analystUserId();
        UUID analyst = chosen == null ? me : chosen;
        if (!analyst.equals(me) && !enters(analyst, s.siteId())) {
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
                       analyst_user_id = ?, test_date = ?, reference = ?, entered_by = ?, version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ? AND version = ?
                """)
            .params(Arrays.asList(reportable == null ? null : reportable.numeric(),
                    reportable == null ? null : reportable.qualifier(), reportable == null ? null : reportable.text(),
                    display, reportable == null ? null : Reportable.ALGORITHM,
                    reportable != null && reportable.mixed(), analyst, testDate, reference, me, me, resultId,
                    r.version()))
            .update();
        if (!changes.isEmpty()) {
            record(s, "RESULT_SAVE", null, changes);
        }
        return timepoint(r.timepointId());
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
        if (r.reference() == null && referenceRequired(s.siteId())) {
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
        return timepoint(r.timepointId());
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
                       st.display_name, t.status AS timepoint_status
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
                        rs.getString("reportable_display"), rs.getString("display_name"));
            })
            .optional()
            .orElseThrow(() -> ApiException.notFound("Result"));
        StudySummary s = studies.get(r.studyId()).study();           // 404 when not visible
        access.requireAt("result.enter", s.siteId());
        if (!s.status().equals("APPROVED")) {
            throw ApiException.invalidState(s.status(), "ENTER_RESULTS");
        }
        if (!List.of("PLANNED", "IN_PROGRESS").contains(r.status())) {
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

    private boolean enters(UUID user, UUID siteId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM app.app_user u
                                 JOIN app.user_site_role r ON r.tenant_id = u.tenant_id AND r.user_id = u.id
                                                          AND r.deleted_at IS NULL
                                 JOIN app.role_permission rp ON rp.tenant_id = r.tenant_id
                                                            AND rp.role_id = r.role_id AND rp.deleted_at IS NULL
                                                            AND rp.permission = 'result.enter'
                                WHERE u.id = ? AND u.status <> 'DEACTIVATED' AND u.deleted_at IS NULL
                                  AND (r.site_id IS NULL OR r.site_id = ?))
                """)
            .params(user, siteId).query(Boolean.class).single();
    }

    private boolean referenceRequired(UUID siteId) {
        return jdbc.sql("""
                SELECT value #>> '{}' FROM app.tenant_setting
                 WHERE setting_key = 'results.reference_required' AND deleted_at IS NULL
                   AND (site_id IS NULL OR site_id = ?)
                 ORDER BY site_id NULLS LAST LIMIT 1
                """)
            .param(siteId).query(String.class).optional().map("true"::equals).orElse(false);
    }

    private void record(StudySummary s, String action, @Nullable String reason, List<FieldChange> changes) {
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(action, "STUDY", s.id(), null, s.studyCode(), s.siteId(), changes, null, reason,
                        null));
    }

    private LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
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
