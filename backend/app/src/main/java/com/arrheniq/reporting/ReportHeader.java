package com.arrheniq.reporting;

import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What every page of a report shows (URS-RPT-002): the company and site, the report and its document number and
 * template version, who generated it and when (UTC and the site's time), page x of y (added by the page layout),
 * and an optional watermark (e.g. DRAFT when the data isn't approved). Templates get it as a map ({@code doc}).
 */
public record ReportHeader(String company, String site, String title, @Nullable String subtitle,
                           String documentNumber, String reportCode, String templateVersion, String generatedBy,
                           String generatedAtUtc, String generatedAtSite, @Nullable String watermark) {

    Map<String, @Nullable Object> asMap() {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        m.put("company", company);
        m.put("site", site);
        m.put("title", title);
        m.put("subtitle", subtitle);
        m.put("documentNumber", documentNumber);
        m.put("reportCode", reportCode);
        m.put("templateVersion", templateVersion);
        m.put("generatedBy", generatedBy);
        m.put("generatedAtUtc", generatedAtUtc);
        m.put("generatedAtSite", generatedAtSite);
        m.put("watermark", watermark);
        return m;
    }
}
