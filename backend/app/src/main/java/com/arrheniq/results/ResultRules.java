package com.arrheniq.results;

import com.arrheniq.kernel.esign.ApprovalLevel;
import com.arrheniq.kernel.esign.ApprovalPolicy;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The rules a result is checked against, shared by results entry and import: its specification test's limits and
 * the previous time point's result for the flags (S4.3), who may be the analyst, whether a reference is required,
 * and today at the site. Runs in the caller's transaction.
 */
@Component
class ResultRules {

    /** The limits of a result, its test method and its time point's position in the schedule. */
    record Spec(ResultFlags.Limits limits, UUID testMethodId, int seq) { }

    private final JdbcClient jdbc;
    private final ApprovalPolicy approvals;

    ResultRules(JdbcClient jdbc, ApprovalPolicy approvals) {
        this.jdbc = jdbc;
        this.approvals = approvals;
    }

    /**
     * How results are approved at the site (tenant setting {@code approval.results}): DOUBLE (level-1 review,
     * then final approval) or SINGLE. Results always need an approval signature, so NONE counts as SINGLE.
     */
    ApprovalLevel approvalLevel(UUID siteId) {
        ApprovalLevel level = approvals.levelFor("results", siteId);
        return level == ApprovalLevel.NONE ? ApprovalLevel.SINGLE : level;
    }

    /** Where a result stands in review (see {@link ResultEntryService.Review}). */
    static String stage(String status, @Nullable OffsetDateTime l1At, @Nullable OffsetDateTime approvedAt,
                        ApprovalLevel level) {
        if (approvedAt != null) {
            return "APPROVED";
        }
        return switch (status) {
            case "SUBMITTED", "NOT_TESTED" -> level == ApprovalLevel.DOUBLE && l1At == null
                    ? "AWAITING_REVIEW" : "AWAITING_APPROVAL";
            case "L1_APPROVED" -> "AWAITING_APPROVAL";
            case "REJECTED" -> "REJECTED";
            default -> "ENTRY";
        };
    }

    /** True when the segregation of duties between entering and reviewing results is on at the site. */
    boolean segregationOfDuties(UUID siteId) {
        return jdbc.sql("""
                SELECT value #>> '{}' FROM app.tenant_setting
                 WHERE setting_key = 'results.segregation_of_duties' AND deleted_at IS NULL
                   AND (site_id IS NULL OR site_id = ?)
                 ORDER BY site_id NULLS LAST LIMIT 1
                """)
            .param(siteId).query(String.class).optional().map(v -> !v.equals("false")).orElse(true);
    }

    /** Evaluates the flags of a numeric result as it would be saved. */
    ResultFlags.Flags flags(UUID resultId, UUID studyId, Reportable reportable, List<ResultValue> values) {
        Spec spec = spec(resultId);
        return ResultFlags.evaluate(spec.limits(), reportable, values,
                previous(studyId, spec.testMethodId(), spec.seq(), spec.limits().decimals()));
    }

    /** The result's limits (OOT variance from the specification, else the test method's defaults). */
    private Spec spec(UUID resultId) {
        return jdbc.sql("""
                SELECT st.lower_limit, st.upper_limit, st.alert_lower, st.alert_upper, st.decimals,
                       COALESCE(st.variance_lower_pct, m.default_variance_lower_pct) AS variance_lower,
                       COALESCE(st.variance_upper_pct, m.default_variance_upper_pct) AS variance_upper,
                       CASE WHEN jsonb_typeof(st.replicate_rule -> 'lower') = 'number'
                            THEN (st.replicate_rule ->> 'lower')::numeric END AS replicate_lower,
                       CASE WHEN jsonb_typeof(st.replicate_rule -> 'upper') = 'number'
                            THEN (st.replicate_rule ->> 'upper')::numeric END AS replicate_upper,
                       st.test_method_id, t.seq
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                  JOIN app.test_method m ON m.tenant_id = st.tenant_id AND m.id = st.test_method_id
                 WHERE r.id = ?
                """)
            .param(resultId)
            .query((rs, _) -> new Spec(new ResultFlags.Limits(rs.getBigDecimal("lower_limit"),
                    rs.getBigDecimal("upper_limit"), rs.getBigDecimal("alert_lower"), rs.getBigDecimal("alert_upper"),
                    rs.getBigDecimal("variance_lower"), rs.getBigDecimal("variance_upper"),
                    rs.getBigDecimal("replicate_lower"), rs.getBigDecimal("replicate_upper"),
                    rs.getObject("decimals", Integer.class)),
                    rs.getObject("test_method_id", UUID.class), rs.getInt("seq")))
            .single();
    }

    /**
     * The previous time point's result of the same test for OOT: the latest earlier time point of the study with a
     * numeric reportable result that wasn't rejected or cancelled, rounded to the specification's decimals.
     */
    private @Nullable BigDecimal previous(UUID studyId, UUID testMethodId, int seq, @Nullable Integer decimals) {
        BigDecimal value = jdbc.sql("""
                SELECT r.reportable_numeric
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                 WHERE t.study_id = ? AND st.test_method_id = ? AND t.seq < ? AND t.deleted_at IS NULL
                   AND r.deleted_at IS NULL AND r.reportable_numeric IS NOT NULL
                   AND r.status NOT IN ('PLANNED', 'REJECTED', 'CANCELLED', 'NOT_TESTED')
                 ORDER BY t.seq DESC LIMIT 1
                """)
            .params(studyId, testMethodId, seq)
            .query((rs, _) -> Objects.requireNonNull(rs.getBigDecimal(1)))
            .optional().orElse(null);
        return value == null || decimals == null ? value : value.setScale(decimals, RoundingMode.HALF_UP);
    }

    /** True unless the user is active and may enter results at the site (an analyst other than the one saving). */
    boolean cannotEnter(UUID user, UUID siteId) {
        return jdbc.sql("""
                SELECT NOT EXISTS (SELECT 1 FROM app.app_user u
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

    boolean referenceRequired(UUID siteId) {
        return jdbc.sql("""
                SELECT value #>> '{}' FROM app.tenant_setting
                 WHERE setting_key = 'results.reference_required' AND deleted_at IS NULL
                   AND (site_id IS NULL OR site_id = ?)
                 ORDER BY site_id NULLS LAST LIMIT 1
                """)
            .param(siteId).query(String.class).optional().map("true"::equals).orElse(false);
    }

    LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
    }

    /** The active users holding the permission at the site today. */
    List<UUID> holders(String permission, UUID siteId) {
        return jdbc.sql("""
                SELECT DISTINCT u.id
                  FROM app.app_user u
                  JOIN app.user_site_role ur ON ur.tenant_id = u.tenant_id AND ur.user_id = u.id
                                            AND ur.deleted_at IS NULL
                  JOIN app.role_permission rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                                             AND rp.deleted_at IS NULL AND rp.permission = ?
                 WHERE u.deleted_at IS NULL AND u.status <> 'DEACTIVATED'
                   AND (ur.site_id IS NULL OR ur.site_id = ?)
                   AND ur.valid_from <= current_date AND (ur.valid_to IS NULL OR ur.valid_to >= current_date)
                """)
            .params(permission, siteId)
            .query((rs, _) -> Objects.requireNonNull(rs.getObject(1, UUID.class)))
            .list();
    }
}
