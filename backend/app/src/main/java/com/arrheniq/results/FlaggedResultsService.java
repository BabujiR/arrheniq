package com.arrheniq.results;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.kernel.security.SiteScope;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The OOS / alert / OOT list (URS-OOT-001; eSTAR out_of_specification.jrxml and out_of_trend.jrxml): flagged
 * results at the user's sites, newest first, with why they were flagged and the investigation they are linked to.
 */
@Service
public class FlaggedResultsService {

    static final int MAX_ITEMS = 500;

    /** A flagged result. */
    public record Item(UUID resultId, UUID timepointId, UUID studyId, String studyCode, String siteCode,
                       String productCode, String lotNumber, String conditionLabel, String label, String testName,
                       @Nullable String reportable, @Nullable String unit, @Nullable BigDecimal lowerLimit,
                       @Nullable BigDecimal upperLimit, String status, boolean oos, boolean alert, boolean oot,
                       @Nullable String flagReason, @Nullable LocalDate testDate, @Nullable String analystName,
                       @Nullable String investigationRef, @Nullable OffsetDateTime submittedAt) { }

    private final JdbcClient jdbc;

    FlaggedResultsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @param flag OOS, ALERT or OOT; null for all three */
    @RequirePermission("result.view")
    @Transactional(readOnly = true)
    public List<Item> list(@Nullable String flag) {
        String flagFilter = switch (flag == null ? "" : flag) {
            case "" -> "(r.oos OR r.alert OR r.oot)";
            case "OOS" -> "r.oos";
            case "ALERT" -> "r.alert";
            case "OOT" -> "r.oot";
            default -> throw ApiException.invalid(List.of(new FieldError("flag", "INVALID_VALUE",
                    "OOS, ALERT or OOT")));
        };
        SiteScope scope = CurrentUserHolder.require().grants().scopeOf("result.view");
        String siteFilter = scope.allSites() ? "" : " AND s.site_id = ANY (CAST(? AS uuid[]))";
        List<Object> params = new ArrayList<>();
        if (!scope.allSites()) {
            params.add(scope.siteIds().stream().map(UUID::toString).toArray(String[]::new));
        }
        return jdbc.sql("""
                SELECT r.id, t.id AS timepoint_id, s.id AS study_id, s.study_code, site.code AS site_code,
                       p.code AS product_code, s.lot_number, COALESCE(cond.label, s.condition_code) AS condition_label,
                       COALESCE(t.label, '') AS label, st.display_name, r.reportable_display, st.unit_code,
                       st.lower_limit, st.upper_limit, r.status, r.oos, r.alert, r.oot, r.flag_reason, r.test_date,
                       COALESCE(u.display_name, u.username) AS analyst_name, r.investigation_ref, r.submitted_at
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.site site ON site.tenant_id = s.tenant_id AND site.id = s.site_id
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                  LEFT JOIN app.app_user u ON u.tenant_id = r.tenant_id AND u.id = r.analyst_user_id
                  LEFT JOIN LATERAL (SELECT dv.label FROM app.dictionary_value dv
                                       JOIN app.dictionary d ON d.tenant_id = dv.tenant_id AND d.id = dv.dictionary_id
                                      WHERE d.code = 'STORAGE_CONDITION' AND dv.code = s.condition_code
                                        AND (dv.site_id IS NULL OR dv.site_id = s.site_id) AND dv.deleted_at IS NULL
                                      ORDER BY dv.site_id NULLS LAST LIMIT 1) cond ON true
                 WHERE r.deleted_at IS NULL AND t.deleted_at IS NULL AND s.deleted_at IS NULL
                   AND r.status <> 'CANCELLED' AND\s""" + flagFilter + siteFilter + """
                 ORDER BY COALESCE(r.test_date, CAST(r.updated_at AS date)) DESC, s.study_code, t.seq, st.sort_order
                 LIMIT\s""" + MAX_ITEMS)
            .params(params)
            .query((rs, _) -> new Item(rs.getObject("id", UUID.class), rs.getObject("timepoint_id", UUID.class),
                    rs.getObject("study_id", UUID.class), rs.getString("study_code"), rs.getString("site_code"),
                    rs.getString("product_code"), rs.getString("lot_number"), rs.getString("condition_label"),
                    rs.getString("label"), rs.getString("display_name"), rs.getString("reportable_display"),
                    rs.getString("unit_code"), rs.getBigDecimal("lower_limit"), rs.getBigDecimal("upper_limit"),
                    rs.getString("status"), rs.getBoolean("oos"), rs.getBoolean("alert"), rs.getBoolean("oot"),
                    rs.getString("flag_reason"), rs.getObject("test_date", LocalDate.class),
                    rs.getString("analyst_name"), rs.getString("investigation_ref"),
                    rs.getObject("submitted_at", OffsetDateTime.class)))
            .list();
    }
}
