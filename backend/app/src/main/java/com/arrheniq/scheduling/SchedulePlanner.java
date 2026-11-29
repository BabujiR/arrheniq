package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.study.PastPullDates;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The pull dates a protocol version gives at a site for an on-stability date, in date order: what the generator
 * stores at approval and what the back-entry check (URS-STU-007) looks at before.
 */
@Component
class SchedulePlanner implements PastPullDates {

    record ProtocolTimepoint(UUID id, BigDecimal value, String unit, String label, int unitsPlanned) { }

    record Planned(ProtocolTimepoint source, long value, PullDate date) {

        String label() {
            return source.label().isBlank() ? value + source.unit().substring(0, 1) : source.label();
        }
    }

    private final JdbcClient jdbc;
    private final SchedulingSettings settings;

    SchedulePlanner(JdbcClient jdbc, SchedulingSettings settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    List<Planned> plan(UUID protocolVersionId, UUID siteId, LocalDate onStabilityDate) {
        SchedulingRules rules = settings.forSite(siteId);
        List<ProtocolTimepoint> source = jdbc.sql("""
                SELECT id, value, unit, COALESCE(label, '') AS label, units_planned FROM app.protocol_timepoint
                 WHERE protocol_version_id = ? AND deleted_at IS NULL
                """)
            .param(protocolVersionId)
            .query((rs, _) -> new ProtocolTimepoint(rs.getObject("id", UUID.class), rs.getBigDecimal("value"),
                    rs.getString("unit"), rs.getString("label"), rs.getInt("units_planned")))
            .list();
        if (source.isEmpty()) {
            throw new IllegalStateException("protocol version " + protocolVersionId + " has no time points");
        }
        List<Planned> planned = new ArrayList<>();
        for (ProtocolTimepoint t : source) {
            long value;
            try {
                value = t.value().longValueExact();
            } catch (ArithmeticException e) {
                throw ApiException.invalid(List.of(new ApiException.FieldError("protocolVersionId", "FORMAT",
                        "time point " + t.value().toPlainString() + " " + t.unit() + " is not a whole number")));
            }
            try {
                planned.add(new Planned(t, value, PullDateCalculator.calculate(onStabilityDate, value, t.unit(), rules)));
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid(List.of(new ApiException.FieldError("onStabilityDate", "NOT_SCHEDULABLE",
                        t.value().toPlainString() + " " + t.unit() + ": " + e.getMessage())));
            }
        }
        planned.sort(Comparator.comparing((Planned p) -> p.date().calculatedDate()).thenComparingLong(Planned::value));
        return planned;
    }

    /** Today's calendar date at the site (ADR 0012). */
    LocalDate today(UUID siteId) {
        String zone = jdbc.sql("SELECT time_zone FROM app.site WHERE id = ?").param(siteId)
                .query(String.class).single();
        return LocalDate.now(ZoneId.of(zone));
    }

    /** Time points after the initial one whose pull date is already past. */
    static List<String> past(List<Planned> planned, LocalDate today) {
        return planned.stream()
                .filter(p -> p.value() > 0 && p.date().scheduledDate().isBefore(today))
                .map(p -> p.label() + " (" + p.date().scheduledDate() + ")")
                .toList();
    }

    @Override
    public List<String> past(UUID protocolVersionId, UUID siteId, LocalDate onStabilityDate) {
        return past(plan(protocolVersionId, siteId, onStabilityDate), today(siteId));
    }
}
