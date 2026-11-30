package com.arrheniq.results;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.esign.ApprovalLevel;
import com.arrheniq.kernel.esign.Signature;
import com.arrheniq.kernel.esign.SignatureService;
import com.arrheniq.kernel.security.Access;
import com.arrheniq.kernel.security.AuthenticatedOnly;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.ReauthEvidence;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.kernel.security.SiteScope;
import com.arrheniq.study.StudyProgressChanged;
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Review and approval of results (URS-REV-001..005; eSTAR BR-043/044, BR-045 replaced). Results are reviewed per
 * time point, all or selected tests ("partial approval"), each step an e-signature on the time point at its
 * version: with {@code approval.results} DOUBLE a level-1 review (REVIEWED, {@code result.approve.l1}) then the
 * final approval (APPROVED, {@code result.approve.final}) by another person; with SINGLE the final approval only.
 * Who entered a result can't review or approve it ({@code results.segregation_of_duties}, on by default).
 * A reviewer rejects results back to the analyst with a reason. Approved results are locked (also in the
 * database); {@code result.edit_approved} reopens one with a reason, which sends it through review again. The time
 * point is completed when all its results are approved, and reopened with them.
 */
@Service
public class ResultReviewService {

    public static final String RECORD_TYPE = "STUDY_TIMEPOINT";

    /** A result chosen for a review step, at the version the reviewer saw. */
    public record Selected(@Nullable UUID resultId, @Nullable Long expectedVersion) { }

    /** A review or approval: the time point's version (what the signature signs), the results and a comment. */
    public record Decision(@Nullable Long expectedVersion, @Nullable List<Selected> results,
                           @Nullable String comment) { }

    /** A rejection: the results and why. */
    public record Rejection(@Nullable List<Selected> results, @Nullable String reason) { }

    /** A time point with results waiting for the user's review or approval. {@code nextStep}: REVIEW or APPROVE. */
    public record QueueItem(UUID timepointId, UUID studyId, String studyCode, String siteCode, String productCode,
                            String lotNumber, String conditionLabel, String label, String nextStep,
                            int awaitingReview, int awaitingApproval, int oos, int oot, int alert,
                            @Nullable OffsetDateTime waitingSince) { }

    private record Tp(UUID id, long version, UUID studyId, String label, String status) { }

    private record Locked(UUID id, long version, String status, String testName, @Nullable String reportable,
                          @Nullable String unit, @Nullable String notTestedReason, boolean oos, boolean alert,
                          boolean oot, @Nullable UUID analyst, @Nullable UUID l1By,
                          @Nullable OffsetDateTime l1At, @Nullable OffsetDateTime approvedAt) { }

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final ResultEntryService entry;
    private final ResultRules rules;
    private final ReviewNotices notices;
    private final SignatureService signatures;
    private final AuditService audit;
    private final Access access;
    private final ApplicationEventPublisher events;

    ResultReviewService(JdbcClient jdbc, StudyService studies, ResultEntryService entry, ResultRules rules,
                        ReviewNotices notices, SignatureService signatures, AuditService audit, Access access,
                        ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.entry = entry;
        this.rules = rules;
        this.notices = notices;
        this.signatures = signatures;
        this.audit = audit;
        this.access = access;
        this.events = events;
    }

    // ------------------------------------------------------------------ queue

    /** Time points with results waiting for the user: level-1 review or final approval, at the user's sites. */
    @AuthenticatedOnly
    @Transactional(readOnly = true)
    public List<QueueItem> queue() {
        CurrentUser me = CurrentUserHolder.require();
        SiteScope l1 = me.grants().scopeOf("result.approve.l1");
        SiteScope fin = me.grants().scopeOf("result.approve.final");
        record Row(UUID timepointId, UUID studyId, String studyCode, UUID siteId, String siteCode,
                   String productCode, String lotNumber, String conditionLabel, String label, String status,
                   @Nullable OffsetDateTime l1At, boolean oos, boolean oot, boolean alert,
                   @Nullable OffsetDateTime since) { }
        List<Row> rows = jdbc.sql("""
                SELECT t.id AS timepoint_id, s.id AS study_id, s.study_code, s.site_id, site.code AS site_code,
                       p.code AS product_code, s.lot_number, COALESCE(cond.label, s.condition_code) AS condition_label,
                       COALESCE(t.label, '') AS label, r.status, r.l1_at, r.oos, r.oot, r.alert,
                       COALESCE(r.l1_at, r.submitted_at, r.updated_at) AS since
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.site site ON site.tenant_id = s.tenant_id AND site.id = s.site_id
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                  LEFT JOIN LATERAL (SELECT dv.label FROM app.dictionary_value dv
                                       JOIN app.dictionary d ON d.tenant_id = dv.tenant_id AND d.id = dv.dictionary_id
                                      WHERE d.code = 'STORAGE_CONDITION' AND dv.code = s.condition_code
                                        AND (dv.site_id IS NULL OR dv.site_id = s.site_id) AND dv.deleted_at IS NULL
                                      ORDER BY dv.site_id NULLS LAST LIMIT 1) cond ON true
                 WHERE r.deleted_at IS NULL AND r.required AND r.approved_at IS NULL
                   AND r.status IN ('SUBMITTED', 'L1_APPROVED', 'NOT_TESTED')
                   AND t.deleted_at IS NULL AND t.status = 'IN_TESTING'
                   AND s.deleted_at IS NULL AND s.status = 'APPROVED'
                 ORDER BY since, s.study_code, t.seq
                 LIMIT 5000
                """)
            .query((rs, _) -> new Row(rs.getObject("timepoint_id", UUID.class), rs.getObject("study_id", UUID.class),
                    rs.getString("study_code"), rs.getObject("site_id", UUID.class), rs.getString("site_code"),
                    rs.getString("product_code"), rs.getString("lot_number"), rs.getString("condition_label"),
                    rs.getString("label"), rs.getString("status"), rs.getObject("l1_at", OffsetDateTime.class),
                    rs.getBoolean("oos"), rs.getBoolean("oot"), rs.getBoolean("alert"),
                    rs.getObject("since", OffsetDateTime.class)))
            .list();
        Map<UUID, ApprovalLevel> levels = new HashMap<>();
        Map<UUID, List<Row>> byTimepoint = new LinkedHashMap<>();
        for (Row r : rows) {
            if (l1.includes(r.siteId()) || fin.includes(r.siteId())) {
                byTimepoint.computeIfAbsent(r.timepointId(), _ -> new ArrayList<>()).add(r);
            }
        }
        List<QueueItem> out = new ArrayList<>();
        for (List<Row> group : byTimepoint.values()) {
            Row first = group.getFirst();
            ApprovalLevel level = levels.computeIfAbsent(first.siteId(), rules::approvalLevel);
            int review = 0;
            int approval = 0;
            int oos = 0;
            int oot = 0;
            int alert = 0;
            for (Row r : group) {
                String stage = ResultRules.stage(r.status(), r.l1At(), null, level);
                if (stage.equals("AWAITING_REVIEW")) {
                    review++;
                } else if (stage.equals("AWAITING_APPROVAL")) {
                    approval++;
                }
                oos += r.oos() ? 1 : 0;
                oot += r.oot() ? 1 : 0;
                alert += r.alert() ? 1 : 0;
            }
            boolean canReview = review > 0 && level == ApprovalLevel.DOUBLE && l1.includes(first.siteId());
            boolean canApprove = approval > 0 && fin.includes(first.siteId());
            if (!canReview && !canApprove) {
                continue;
            }
            out.add(new QueueItem(first.timepointId(), first.studyId(), first.studyCode(), first.siteCode(),
                    first.productCode(), first.lotNumber(), first.conditionLabel(), first.label(),
                    canReview ? "REVIEW" : "APPROVE", review, approval, oos, oot, alert, first.since()));
        }
        return out;
    }

    // ------------------------------------------------------------------ signing

    /** Level-1 review (REVIEWED) of the selected results, signed on the time point. */
    @RequirePermission("result.approve.l1")
    @Transactional
    public ResultEntryService.TimepointResults review(UUID timepointId, Decision in,
                                                      Supplier<ReauthEvidence> reauthentication) {
        return sign(timepointId, in, false, reauthentication);
    }

    /** Final approval (APPROVED) of the selected results, signed on the time point; they are locked. */
    @RequirePermission("result.approve.final")
    @Transactional
    public ResultEntryService.TimepointResults approve(UUID timepointId, Decision in,
                                                       Supplier<ReauthEvidence> reauthentication) {
        return sign(timepointId, in, true, reauthentication);
    }

    private ResultEntryService.TimepointResults sign(UUID timepointId, Decision in, boolean finalStep,
                                                     Supplier<ReauthEvidence> reauthentication) {
        String permission = finalStep ? "result.approve.final" : "result.approve.l1";
        String action = finalStep ? "APPROVE_RESULTS" : "REVIEW_RESULTS";
        Tp tp = lockedTimepoint(timepointId);
        StudySummary s = studies.get(tp.studyId()).study();          // 404 when not visible
        access.requireAt(permission, s.siteId());
        if (!s.status().equals("APPROVED") || !tp.status().equals("IN_TESTING")) {
            throw ApiException.invalidState(tp.status(), action);
        }
        Long expected = in.expectedVersion();
        if (expected == null || expected != tp.version()) {
            throw ApiException.versionConflict();
        }
        ApprovalLevel level = rules.approvalLevel(s.siteId());
        if (!finalStep && level != ApprovalLevel.DOUBLE) {
            throw ApiException.invalidState(level.name(), action);
        }
        List<Locked> selected = lockedResults(timepointId, in.results());
        UUID me = CurrentUserHolder.require().userId();
        boolean sod = rules.segregationOfDuties(s.siteId());
        String want = finalStep ? "AWAITING_APPROVAL" : "AWAITING_REVIEW";
        for (Locked r : selected) {
            String stage = ResultRules.stage(r.status(), r.l1At(), r.approvedAt(), level);
            if (!stage.equals(want)) {
                throw ApiException.invalidState(stage, action);
            }
            if (sod && entered(r.id(), me)) {
                throw ApiException.segregationOfDuties();       // URS-REV-005: no self-approval
            }
            if (finalStep && me.equals(r.l1By())) {
                throw ApiException.segregationOfDuties();       // the final approval is by someone else
            }
        }

        String meaning = finalStep ? "APPROVED" : "REVIEWED";
        List<Map<String, @Nullable Object>> content = new ArrayList<>();
        for (Locked r : selected) {
            Map<String, @Nullable Object> m = new LinkedHashMap<>();
            m.put("id", r.id());
            m.put("version", r.version());
            m.put("test", r.testName());
            m.put("status", r.status());
            m.put("reportable", r.reportable());
            m.put("unit", r.unit());
            m.put("notTestedReason", r.notTestedReason());
            m.put("oos", r.oos());
            m.put("alert", r.alert());
            m.put("oot", r.oot());
            content.add(m);
        }
        Map<String, @Nullable Object> signed = new LinkedHashMap<>();
        signed.put("timepoint", timepointId);
        signed.put("study", s.studyCode());
        signed.put("label", tp.label());
        signed.put("meaning", meaning);
        signed.put("results", content);

        audit.open(finalStep ? "result.approve" : "result.review");
        ReauthEvidence evidence = reauthentication.get();
        Signature signature = signatures.sign(RECORD_TYPE, timepointId, tp.version(), s.studyCode() + " " + tp.label(),
                s.siteId(), signed, meaning, in.comment(), evidence);

        String[] ids = selected.stream().map(r -> r.id().toString()).toArray(String[]::new);
        if (finalStep) {
            jdbc.sql("""
                    UPDATE app.test_result
                       SET status = CASE WHEN status IN ('SUBMITTED', 'L1_APPROVED') THEN 'APPROVED' ELSE status END,
                           approval_signature_id = ?, approved_by = ?, approved_at = clock_timestamp(),
                           version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ANY (CAST(? AS uuid[]))
                    """)
                .params(signature.id(), me, me, ids).update();
        } else {
            jdbc.sql("""
                    UPDATE app.test_result
                       SET status = CASE WHEN status = 'SUBMITTED' THEN 'L1_APPROVED' ELSE status END,
                           l1_signature_id = ?, l1_by = ?, l1_at = clock_timestamp(),
                           version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ANY (CAST(? AS uuid[]))
                    """)
                .params(signature.id(), me, me, ids).update();
        }
        boolean complete = finalStep && jdbc.sql("""
                SELECT NOT EXISTS (SELECT 1 FROM app.test_result
                                    WHERE study_timepoint_id = ? AND deleted_at IS NULL AND required
                                      AND status <> 'CANCELLED' AND approved_at IS NULL)
                """).param(timepointId).query(Boolean.class).single();
        if (complete) {
            jdbc.sql("""
                    UPDATE app.study_timepoint SET status = 'COMPLETED', testing_completed_on = ?,
                           testing_completed_by = ?, completed_at = clock_timestamp(), version = version + 1,
                           updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ?
                    """)
                .params(rules.today(s.siteId()), me, me, timepointId).update();
        } else {
            bumpTimepoint(timepointId, me);         // the next signature needs a new intent
        }

        List<FieldChange> changes = new ArrayList<>();
        for (Locked r : selected) {
            String next = finalStep ? (r.status().equals("NOT_TESTED") ? "NOT_TESTED (approved)" : "APPROVED")
                    : (r.status().equals("NOT_TESTED") ? "NOT_TESTED (reviewed)" : "L1_APPROVED");
            changes.add(new FieldChange(tp.label() + "." + r.testName() + ".status", r.status(), next));
        }
        changes.add(new FieldChange("signature", null, signature.id().toString()));
        if (complete) {
            changes.add(new FieldChange(tp.label() + ".status", tp.status(), "COMPLETED"));
        }
        record(s, finalStep ? "RESULT_APPROVE" : "RESULT_REVIEW", null, null, changes);
        if (!finalStep) {
            notices.reviewersOf(s, timepointId, tp.label(), true);
        }
        if (complete) {
            events.publishEvent(new StudyProgressChanged(s.id(), null));   // the study may be complete now
        }
        return entry.timepoint(timepointId);
    }

    // ------------------------------------------------------------------ rejecting and reopening

    /** Sends results under review back to the analyst with a reason (URS-REV-004); they are entered again. */
    @AuthenticatedOnly
    @Transactional
    public ResultEntryService.TimepointResults reject(UUID timepointId, Rejection in) {
        Tp tp = lockedTimepoint(timepointId);
        StudySummary s = studies.get(tp.studyId()).study();
        if (!access.hasAt("result.approve.l1", s.siteId()) && !access.hasAt("result.approve.final", s.siteId())) {
            throw new AccessDeniedException("ARQ-AUTHZ-001: missing permission result.approve.l1 or "
                    + "result.approve.final for site");
        }
        String reason = trim(in.reason());
        if (reason == null || reason.length() < 3) {
            throw invalid("reason", "REQUIRED", "why the results go back to the analyst");
        }
        if (reason.length() > 1000) {
            throw invalid("reason", "TOO_LONG", "at most 1000 characters");
        }
        if (!tp.status().equals("IN_TESTING")) {
            throw ApiException.invalidState(tp.status(), "REJECT_RESULTS");
        }
        ApprovalLevel level = rules.approvalLevel(s.siteId());
        List<Locked> selected = lockedResults(timepointId, in.results());
        for (Locked r : selected) {
            String stage = ResultRules.stage(r.status(), r.l1At(), r.approvedAt(), level);
            if (!stage.equals("AWAITING_REVIEW") && !stage.equals("AWAITING_APPROVAL")) {
                throw ApiException.invalidState(stage, "REJECT_RESULTS");
            }
        }
        UUID me = CurrentUserHolder.require().userId();
        audit.open("result.reject");
        List<FieldChange> changes = new ArrayList<>();
        for (Locked r : selected) {
            jdbc.sql("""
                    UPDATE app.test_result SET status = 'REJECTED', rejected_by = ?, rejected_at = clock_timestamp(),
                           rejected_reason = ?, l1_signature_id = NULL, l1_by = NULL, l1_at = NULL,
                           version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ?
                    """)
                .params(me, reason, me, r.id()).update();
            changes.add(new FieldChange(tp.label() + "." + r.testName() + ".status", r.status(), "REJECTED"));
        }
        record(s, "RESULT_REJECT", reason, null, changes);
        for (Locked r : selected) {
            UUID analyst = r.analyst();
            if (analyst != null && !analyst.equals(me)) {
                notices.analystOf(s, timepointId, tp.label(), r.id(), r.testName(), analyst, "RESULT_REJECTED",
                        reason, r.version() + 1);
            }
        }
        return entry.timepoint(timepointId);
    }

    /**
     * Reopens an approved result for correction with a reason (URS-REV-003; replaces eSTAR's shared data-lock
     * password): it goes back to the analyst as a draft, is submitted and reviewed and approved again, and its time
     * point is back in testing.
     */
    @RequirePermission("result.edit_approved")
    @Transactional
    public ResultEntryService.TimepointResults reopen(UUID resultId, @Nullable Long expectedVersion,
                                                      @Nullable String reason) {
        record Row(UUID timepointId, long version, @Nullable OffsetDateTime approvedAt, String status,
                   String testName, @Nullable UUID analyst) { }
        Row r = jdbc.sql("""
                SELECT r.study_timepoint_id, r.version, r.approved_at, r.status, st.display_name, r.analyst_user_id
                  FROM app.test_result r
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                 WHERE r.id = ? AND r.deleted_at IS NULL
                   FOR UPDATE OF r
                """)
            .param(resultId)
            .query((rs, _) -> new Row(rs.getObject("study_timepoint_id", UUID.class), rs.getLong("version"),
                    rs.getObject("approved_at", OffsetDateTime.class), rs.getString("status"),
                    rs.getString("display_name"), rs.getObject("analyst_user_id", UUID.class)))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Result"));
        Tp tp = lockedTimepoint(r.timepointId());
        StudySummary s = studies.get(tp.studyId()).study();
        access.requireAt("result.edit_approved", s.siteId());
        if (r.approvedAt() == null || !(s.status().equals("APPROVED") || s.status().equals("COMPLETED"))) {
            throw ApiException.invalidState(r.status(), "REOPEN");
        }
        if (expectedVersion == null || expectedVersion != r.version()) {
            throw ApiException.versionConflict();
        }
        String why = trim(reason);
        if (why == null || why.length() < 3) {
            throw invalid("reason", "REQUIRED", "why the approved result is reopened");
        }
        if (why.length() > 1000) {
            throw invalid("reason", "TOO_LONG", "at most 1000 characters");
        }
        UUID me = CurrentUserHolder.require().userId();
        audit.open("result.reopen");
        jdbc.sql("""
                UPDATE app.test_result SET status = 'IN_PROGRESS', approved_at = NULL, approved_by = NULL,
                       approval_signature_id = NULL, l1_signature_id = NULL, l1_by = NULL, l1_at = NULL,
                       reopen_count = reopen_count + 1, reopen_reason = ?, version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ?
                """)
            .params(why, me, resultId).update();
        List<FieldChange> changes = new ArrayList<>(List.of(
                new FieldChange(tp.label() + "." + r.testName() + ".status", r.status(), "IN_PROGRESS")));
        if (tp.status().equals("COMPLETED")) {
            jdbc.sql("""
                    UPDATE app.study_timepoint SET status = 'IN_TESTING', testing_completed_on = NULL,
                           testing_completed_by = NULL, completed_at = NULL, version = version + 1,
                           updated_at = clock_timestamp(), updated_by = ?
                     WHERE id = ?
                    """)
                .params(me, tp.id()).update();
            changes.add(new FieldChange(tp.label() + ".status", "COMPLETED", "IN_TESTING"));
        } else {
            bumpTimepoint(tp.id(), me);
        }
        record(s, "RESULT_REOPEN", why, "APPROVED", changes);
        if (tp.status().equals("COMPLETED")) {
            events.publishEvent(new StudyProgressChanged(s.id(), why));   // a completed study is open again
        }
        UUID analyst = r.analyst();
        if (analyst != null && !analyst.equals(me)) {
            notices.analystOf(s, tp.id(), tp.label(), resultId, r.testName(), analyst, "RESULT_REOPENED", why,
                    r.version() + 1);
        }
        return entry.timepoint(tp.id());
    }

    // ------------------------------------------------------------------ helpers

    private Tp lockedTimepoint(UUID timepointId) {
        return jdbc.sql("""
                SELECT id, version, study_id, COALESCE(label, '') AS label, status FROM app.study_timepoint
                 WHERE id = ? AND deleted_at IS NULL
                   FOR UPDATE
                """)
            .param(timepointId)
            .query((rs, _) -> new Tp(rs.getObject("id", UUID.class), rs.getLong("version"),
                    rs.getObject("study_id", UUID.class), rs.getString("label"), rs.getString("status")))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Time point"));
    }

    /** The selected results of the time point, locked, each at the version given. */
    private List<Locked> lockedResults(UUID timepointId, @Nullable List<Selected> given) {
        if (given == null || given.isEmpty()) {
            throw invalid("results", "REQUIRED", "choose at least one result");
        }
        Map<UUID, Long> versions = new LinkedHashMap<>();
        for (Selected sel : given) {
            UUID id = sel.resultId();
            Long v = sel.expectedVersion();
            if (id == null || v == null) {
                throw invalid("results", "REQUIRED", "each result with its version");
            }
            if (versions.put(id, v) != null) {
                throw invalid("results", "DUPLICATE", "a result is chosen twice");
            }
        }
        List<Locked> out = jdbc.sql("""
                SELECT r.id, r.version, r.status, st.display_name, r.reportable_display, st.unit_code,
                       r.not_tested_reason, r.oos, r.alert, r.oot, r.analyst_user_id, r.l1_by, r.l1_at,
                       r.approved_at
                  FROM app.test_result r
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                 WHERE r.study_timepoint_id = ? AND r.id = ANY (CAST(? AS uuid[])) AND r.deleted_at IS NULL
                 ORDER BY st.sort_order, st.display_name
                   FOR UPDATE OF r
                """)
            .params(timepointId, versions.keySet().stream().map(UUID::toString).toArray(String[]::new))
            .query((rs, _) -> new Locked(rs.getObject("id", UUID.class), rs.getLong("version"),
                    rs.getString("status"), rs.getString("display_name"), rs.getString("reportable_display"),
                    rs.getString("unit_code"), rs.getString("not_tested_reason"), rs.getBoolean("oos"),
                    rs.getBoolean("alert"), rs.getBoolean("oot"), rs.getObject("analyst_user_id", UUID.class),
                    rs.getObject("l1_by", UUID.class), rs.getObject("l1_at", OffsetDateTime.class),
                    rs.getObject("approved_at", OffsetDateTime.class)))
            .list();
        if (out.size() != versions.size()) {
            throw ApiException.notFound("Result");
        }
        Set<UUID> conflicts = new HashSet<>();
        for (Locked r : out) {
            if (versions.get(r.id()) != r.version()) {
                conflicts.add(r.id());
            }
        }
        if (!conflicts.isEmpty()) {
            throw ApiException.versionConflict();
        }
        return out;
    }

    /**
     * True if the user entered the result: its analyst, the last one to save it, who typed a replicate, or who
     * recorded it as not tested.
     */
    private boolean entered(UUID resultId, UUID user) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM app.test_result r
                                WHERE r.id = ? AND (r.analyst_user_id = ? OR r.entered_by = ?
                                                    OR (r.status = 'NOT_TESTED' AND r.updated_by = ?)))
                    OR EXISTS (SELECT 1 FROM app.result_replicate x
                                WHERE x.test_result_id = ? AND (x.created_by = ? OR x.updated_by = ?))
                """)
            .params(resultId, user, user, user, resultId, user, user)
            .query(Boolean.class).single();
    }

    private void bumpTimepoint(UUID timepointId, UUID me) {
        jdbc.sql("""
                UPDATE app.study_timepoint SET version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ?
                """)
            .params(me, timepointId).update();
    }

    private void record(StudySummary s, String action, @Nullable String reason, @Nullable String statusBefore,
                        List<FieldChange> changes) {
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(action, "STUDY", s.id(), null, s.studyCode(), s.siteId(), changes, statusBefore,
                        reason, null));
    }

    private static @Nullable String trim(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ApiException invalid(String field, String code, String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
