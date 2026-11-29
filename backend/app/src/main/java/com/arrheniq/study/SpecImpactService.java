package com.arrheniq.study;

import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.kernel.security.SiteScope;
import com.arrheniq.masterdata.SpecComparison;
import com.arrheniq.masterdata.SpecVersionDetails;
import com.arrheniq.masterdata.SpecificationService;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Impact preview of a specification version (URS-MD-005). Read-only: it changes nothing. Visible with {@code
 * masterdata.view} at the specification's site; the studies are listed only with {@code study.view} there.
 */
@Service
public class SpecImpactService {

    private final JdbcClient jdbc;
    private final SpecificationService specifications;

    SpecImpactService(JdbcClient jdbc, SpecificationService specifications) {
        this.jdbc = jdbc;
        this.specifications = specifications;
    }

    @RequirePermission("masterdata.view")
    @Transactional(readOnly = true)
    public SpecImpact impact(UUID specVersionId) {
        SpecVersionDetails v = specifications.version(specVersionId);      // 404 when not visible
        SpecVersionDetails effective = comparedWith(v);
        List<SpecComparison.TestChange> changes = effective == null ? List.of()
                : SpecComparison.compare(effective.tests(), v.tests());

        SiteScope scope = CurrentUserHolder.require().grants().scopeOf("study.view");
        UUID site = v.specification().siteId();
        boolean visible = scope.allSites() || scope.siteIds().contains(site);
        List<SpecImpact.AffectedStudy> studies = !visible ? List.of() : jdbc.sql("""
                SELECT s.id, s.study_code, s.lot_number, s.condition_code, s.status, sv.version_no,
                       (SELECT min(t.scheduled_date) FROM app.study_timepoint t
                         WHERE t.tenant_id = s.tenant_id AND t.study_id = s.id AND t.status = 'SCHEDULED'
                           AND t.deleted_at IS NULL AND NOT t.back_entered) AS next_pull_date
                  FROM app.study s
                  JOIN app.spec_version sv ON sv.tenant_id = s.tenant_id AND sv.id = s.spec_version_id
                 WHERE sv.specification_id = ? AND s.deleted_at IS NULL
                   AND s.status IN ('DRAFT', 'IN_REVIEW', 'APPROVED')
                 ORDER BY CASE s.status WHEN 'APPROVED' THEN 0 WHEN 'IN_REVIEW' THEN 1 ELSE 2 END, s.study_code
                """)
            .param(v.specification().id())
            .query((rs, _) -> {
                String status = rs.getString("status");
                return new SpecImpact.AffectedStudy(rs.getObject("id", UUID.class), rs.getString("study_code"),
                        rs.getString("lot_number"), rs.getString("condition_code"), status, rs.getInt("version_no"),
                        rs.getObject("next_pull_date", LocalDate.class),
                        status.equals("APPROVED") ? "KEEPS_ITS_VERSION" : "LOG_IN_AGAIN");
            })
            .list();
        return new SpecImpact(v.id(), v.versionNo(), v.status(), effective == null ? null : effective.id(),
                effective == null ? null : effective.versionNo(), changes, visible, studies);
    }

    /** The effective version to compare with; none when there isn't one or this is it. */
    private @Nullable SpecVersionDetails comparedWith(SpecVersionDetails v) {
        UUID effectiveId = v.specification().effectiveVersionId();
        return effectiveId == null || effectiveId.equals(v.id()) ? null : specifications.version(effectiveId);
    }
}
