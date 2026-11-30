package com.arrheniq.reporting;

import com.arrheniq.kernel.esign.Signature;
import com.arrheniq.masterdata.SpecTest;
import com.arrheniq.masterdata.SpecVersionDetails;
import com.arrheniq.masterdata.SpecificationService;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Specification summary (reports-catalog; URS-RPT-001): one specification version, its tests with the acceptance
 * criteria as written on the screen, alert, OOT and replicate limits, and its signatures. Read through
 * {@link SpecificationService#version}, the service of the specification page. A version that isn't EFFECTIVE (or
 * SUPERSEDED / RETIRED for history) is marked DRAFT.
 */
@Component
class SpecificationReport implements ReportDefinition {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm z", Locale.US);

    private final SpecificationService specifications;

    SpecificationReport(SpecificationService specifications) {
        this.specifications = specifications;
    }

    @Override
    public String code() {
        return "SPECIFICATION";
    }

    @Override
    public String template() {
        return "specification";
    }

    @Override
    public String templateVersion() {
        return "1.0";
    }

    @Override
    public Prepared prepare(JsonNode parameters) {
        UUID versionId = ReportDefinition.uuid(parameters, "specVersionId");
        SpecVersionDetails v = specifications.version(versionId);
        boolean released = List.of("EFFECTIVE", "SUPERSEDED", "RETIRED").contains(v.status());
        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("specVersionId", versionId.toString());
        return new Prepared("Specification " + v.specification().specNumber() + " v" + v.versionNo(),
                v.specification().productCode() + " · " + v.specification().title(), v.specification().siteId(),
                released ? null : "DRAFT", stored, v);
    }

    @Override
    public Map<String, Object> model(Prepared prepared, ZoneId zone) {
        SpecVersionDetails v = (SpecVersionDetails) prepared.data();
        List<Map<String, Object>> tests = new ArrayList<>();
        for (SpecTest t : v.tests()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", t.testCode());
            row.put("name", t.displayName());
            row.put("criterion", Limits.criterion(t));
            row.put("alert", Limits.range(t.alertLower(), t.alertUpper(), t.decimals(), "≥ ", "≤ "));
            row.put("oot", Limits.oot(t.varianceLowerPct(), t.varianceUpperPct()));
            row.put("replicate", Limits.replicate(t));
            row.put("replicates", t.replicates());
            tests.add(row);
        }
        List<Map<String, Object>> signatures = new ArrayList<>();
        for (Signature s : v.signatures()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("meaning", label(s.meaning()));
            row.put("name", s.signerName());
            row.put("at", TIME.format(s.signedAt().atZone(zone)));
            row.put("status", s.status());
            row.put("comment", s.comment() == null ? "" : s.comment());
            signatures.add(row);
        }
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("product", v.specification().productCode() + " · " + v.specification().productName());
        spec.put("specification", v.specification().specNumber() + " · " + v.specification().title());
        spec.put("version", v.versionNo());
        spec.put("changeSummary", v.changeSummary() == null ? "" : v.changeSummary());
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("spec", spec);
        model.put("status", label(v.status()));
        model.put("effectiveFrom", v.effectiveFrom() == null ? "—" : DAY.format(v.effectiveFrom()));
        model.put("tests", tests);
        model.put("signatures", signatures);
        return model;
    }

    private static String label(String code) {
        String s = code.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Limits written as on the screen ({@code spec/limits.ts}). */
    static final class Limits {

        private Limits() { }

        static String criterion(SpecTest t) {
            if (t.resultsFormat().equals("TEXT")) {
                String text = t.textLimit();
                return text == null || text.isBlank() ? "Report" : text.trim();
            }
            String unit = t.unitCode() == null ? "" : " " + t.unitCode();
            String r = range(t.lowerLimit(), t.upperLimit(), t.decimals(), "NLT ", "NMT ");
            return r.isEmpty() ? "Report" : r + unit;
        }

        static String replicate(SpecTest t) {
            String r = range(t.replicateLower(), t.replicateUpper(), t.decimals(), "≥ ", "≤ ");
            return r.isEmpty() ? "" : "each " + r;
        }

        static String oot(@Nullable BigDecimal fall, @Nullable BigDecimal rise) {
            List<String> parts = new ArrayList<>();
            if (fall != null) {
                parts.add("fall ≥ " + fall.stripTrailingZeros().toPlainString() + " %");
            }
            if (rise != null) {
                parts.add("rise ≥ " + rise.stripTrailingZeros().toPlainString() + " %");
            }
            return parts.isEmpty() ? "library default" : String.join(" · ", parts);
        }

        static String range(@Nullable BigDecimal lo, @Nullable BigDecimal hi, @Nullable Integer decimals,
                            String onlyLower, String onlyUpper) {
            if (lo != null && hi != null) {
                return fmt(lo, decimals) + " – " + fmt(hi, decimals);
            }
            if (lo != null) {
                return onlyLower + fmt(lo, decimals);
            }
            return hi != null ? onlyUpper + fmt(hi, decimals) : "";
        }

        static String fmt(BigDecimal v, @Nullable Integer decimals) {
            return decimals != null && decimals >= 0 && decimals <= 6
                    ? v.setScale(decimals, RoundingMode.HALF_UP).toPlainString()
                    : v.stripTrailingZeros().toPlainString();
        }
    }
}
