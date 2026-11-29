package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.kernel.security.SiteScope;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Pulls across studies for the work list and calendar (URS-SCH-005). Read-only; sites in the user's
 * {@code schedule.view} scope. Pulls whose window has started (due now or overdue) are always included, whatever the
 * range, so they can't drop out of sight when the window spans two weeks or the pull is late.
 */
@Service
public class PullCalendarService {

    /** At most about three months per request. */
    static final int MAX_DAYS = 93;

    private final JdbcClient jdbc;

    PullCalendarService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @RequirePermission("schedule.view")
    @Transactional(readOnly = true)
    public PullCalendar pulls(LocalDate from, LocalDate to, @Nullable UUID siteId, @Nullable String storageLocation) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > MAX_DAYS) {
            throw ApiException.invalid(List.of(new ApiException.FieldError("to", "OUT_OF_RANGE",
                    "from ≤ to, at most " + MAX_DAYS + " days")));
        }
        SiteScope scope = CurrentUserHolder.require().grants().scopeOf("schedule.view");
        StringBuilder where = new StringBuilder();
        List<Object> params = new ArrayList<>();
        if (!scope.allSites()) {
            where.append(" AND s.site_id = ANY (CAST(? AS uuid[]))");
            params.add(scope.siteIds().stream().map(UUID::toString).toArray(String[]::new));
        }
        if (siteId != null) {
            where.append(" AND s.site_id = ?");
            params.add(siteId);
        }
        if (storageLocation != null && !storageLocation.isBlank()) {
            where.append(" AND s.storage_location_code = ?");
            params.add(storageLocation.trim().toUpperCase(Locale.ROOT));
        }
        List<Object> all = new ArrayList<>(List.of(from, to));
        all.addAll(params);
        List<PullCalendar.Pull> pulls = jdbc.sql("""
                SELECT t.id AS timepoint_id, t.version, s.id AS study_id, s.study_code, s.site_id, st.code AS site_code,
                       st.time_zone, p.code AS product_code, p.name AS product_name, s.lot_number,
                       COALESCE(cond.label, s.condition_code) AS condition_label, s.storage_location_code,
                       COALESCE(loc.label, s.storage_location_code) AS storage_location_label,
                       COALESCE(t.label, '') AS label, t.scheduled_date, t.window_days_before, t.window_days_after,
                       t.units_planned, t.status, t.back_entered, t.date_rule_applied
                  FROM app.study_timepoint t
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.site st ON st.tenant_id = s.tenant_id AND st.id = s.site_id
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                  LEFT JOIN LATERAL (SELECT dv.label FROM app.dictionary_value dv
                                       JOIN app.dictionary d ON d.tenant_id = dv.tenant_id AND d.id = dv.dictionary_id
                                      WHERE d.code = 'STORAGE_CONDITION' AND dv.code = s.condition_code
                                        AND (dv.site_id IS NULL OR dv.site_id = s.site_id) AND dv.deleted_at IS NULL
                                      ORDER BY dv.site_id NULLS LAST LIMIT 1) cond ON true
                  LEFT JOIN LATERAL (SELECT dv.label FROM app.dictionary_value dv
                                       JOIN app.dictionary d ON d.tenant_id = dv.tenant_id AND d.id = dv.dictionary_id
                                      WHERE d.code = 'STORAGE_LOCATION' AND dv.code = s.storage_location_code
                                        AND (dv.site_id IS NULL OR dv.site_id = s.site_id) AND dv.deleted_at IS NULL
                                      ORDER BY dv.site_id NULLS LAST LIMIT 1) loc ON true
                 WHERE t.deleted_at IS NULL AND s.deleted_at IS NULL AND s.status = 'APPROVED'
                   AND t.status = 'SCHEDULED'
                   AND (t.scheduled_date BETWEEN ? AND ?
                        OR (NOT t.back_entered
                            AND t.scheduled_date - t.window_days_before <= (now() AT TIME ZONE st.time_zone)::date))
                """ + where + " ORDER BY t.scheduled_date, s.study_code, t.seq LIMIT 2000")
            .params(all)
            .query((rs, _) -> {
                LocalDate pull = rs.getObject("scheduled_date", LocalDate.class);
                LocalDate wFrom = pull.minusDays(rs.getInt("window_days_before"));
                LocalDate wTo = pull.plusDays(rs.getInt("window_days_after"));
                LocalDate today = LocalDate.now(ZoneId.of(rs.getString("time_zone")));
                return new PullCalendar.Pull(rs.getObject("timepoint_id", UUID.class), rs.getLong("version"),
                        rs.getObject("study_id", UUID.class), rs.getString("study_code"),
                        rs.getObject("site_id", UUID.class), rs.getString("site_code"), rs.getString("product_code"),
                        rs.getString("product_name"), rs.getString("lot_number"), rs.getString("condition_label"),
                        rs.getString("storage_location_code"), rs.getString("storage_location_label"),
                        rs.getString("label"), pull, wFrom, wTo, rs.getInt("units_planned"),
                        PullState.of(rs.getString("status"), wFrom, wTo, today, rs.getBoolean("back_entered")),
                        rs.getString("date_rule_applied"), today);
            })
            .list();
        // overdue first, then by date
        List<PullCalendar.Pull> sorted = pulls.stream()
                .sorted(Comparator.comparing((PullCalendar.Pull p) -> p.state() != PullState.OVERDUE)
                        .thenComparing(PullCalendar.Pull::pullDate))
                .toList();

        StringBuilder siteWhere = new StringBuilder();
        List<Object> holidayParams = new ArrayList<>(List.of(from, to));
        if (!scope.allSites()) {
            siteWhere.append(" AND s.id = ANY (CAST(? AS uuid[]))");
            holidayParams.add(scope.siteIds().stream().map(UUID::toString).toArray(String[]::new));
        }
        if (siteId != null) {
            siteWhere.append(" AND s.id = ?");
            holidayParams.add(siteId);
        }
        List<PullCalendar.Holiday> holidays = jdbc.sql("""
                SELECT s.id, s.code, CAST(d AS date) AS day
                  FROM app.site s, jsonb_array_elements_text(s.holiday_calendar) AS d
                 WHERE s.deleted_at IS NULL AND CAST(d AS date) BETWEEN ? AND ?""" + siteWhere + " ORDER BY day, s.code")
            .params(holidayParams)
            .query((rs, _) -> new PullCalendar.Holiday(rs.getObject("id", UUID.class), rs.getString("code"),
                    rs.getObject("day", LocalDate.class)))
            .list();
        return new PullCalendar(from, to, sorted, holidays);
    }
}
