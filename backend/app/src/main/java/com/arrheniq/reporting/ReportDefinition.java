package com.arrheniq.reporting;

import com.arrheniq.kernel.api.ApiException;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One kind of report (URS-RPT-001): its code, template and template version, and how it reads its data. The data
 * comes from the module's application service that the screen uses (URS-RPT-003); that service also checks the
 * user's permission to see it.
 */
interface ReportDefinition {

    /** e.g. SPECIFICATION */
    String code();

    /** the template under {@code classpath:reports/} */
    String template();

    /** changes whenever the template's content or layout changes; printed on every page */
    String templateVersion();

    /** Reads the report's data for these parameters (400 for bad parameters; the service checks access). */
    Prepared prepare(JsonNode parameters);

    /** The template's variables (maps, lists and strings), with dates in the site's time zone {@code zone}. */
    Map<String, Object> model(Prepared prepared, ZoneId zone);

    /**
     * What a report will show: its title and subtitle, the site it belongs to, a watermark (e.g. when the data isn't
     * approved), the parameters as stored, and the data read for the template.
     */
    record Prepared(String title, @Nullable String subtitle, @Nullable UUID siteId, @Nullable String watermark,
                    Map<String, Object> parameters, Object data) { }

    /** A required UUID parameter, or 400. */
    static UUID uuid(JsonNode parameters, String name) {
        JsonNode v = parameters.path(name);
        try {
            return UUID.fromString(v.asString(""));
        } catch (IllegalArgumentException e) {
            throw ApiException.invalid(List.of(new ApiException.FieldError("parameters." + name,
                    v.isMissingNode() ? "REQUIRED" : "INVALID", "a record id")));
        }
    }
}
