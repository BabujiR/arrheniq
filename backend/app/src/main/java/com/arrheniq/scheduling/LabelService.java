package com.arrheniq.scheduling;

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
import com.arrheniq.scheduling.labels.LabelRenderer;
import com.arrheniq.study.StudyDetails;
import com.arrheniq.study.StudyService;
import com.arrheniq.study.StudySummary;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Sample labels (URS-LBL-002/003/004): the fixed templates, the time points to label with how often each was
 * printed, printing (PDF or ZPL) and the print log. One label per unit planned by default. Each label carries the
 * time point's barcode ({@link SampleBarcode}), the one the pull scan checks. Labels can be printed before
 * approval (from the protocol's planned time points) so that, with {@code labels.required_for_study_approval},
 * they exist before the study is approved.
 *
 * <p>Printing a barcode that was printed before is a <b>reprint</b>: it needs {@code label.reprint} and a reason
 * and is flagged in the log (URS-LBL-002). Every job is logged with its time points, copies, format and the
 * SHA-256 of the output, and audited on the study. Note: adding a time point renumbers the later ones, so their
 * barcodes change; reprint their labels.
 */
@Service
public class LabelService {

    static final int MAX_COPIES = 500;
    static final int MAX_LABELS = 2000;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);

    public record Template(String code, String name, String symbology) { }

    /** A time point to label: its barcode, planned units and how many labels were printed so far. */
    public record LabelTimepoint(int seq, String label, LocalDate pullDate, int unitsPlanned, String status,
                                 String barcode, int printed) { }

    /** One print job of the log. */
    public record PrintJob(UUID id, OffsetDateTime printedAt, String printedBy, String templateCode, String format,
                           int labelCount, boolean reprint, @Nullable String reason, List<String> barcodes,
                           String sha256) { }

    public record LabelOptions(List<Template> templates, List<LabelTimepoint> timepoints, List<PrintJob> jobs,
                               boolean requiredForApproval, boolean planned) { }

    public record PrintItem(@Nullable Integer seq, @Nullable Integer copies) { }

    /** Template code, format (PDF_LABELS, PDF_SHEET or ZPL), the time points and copies, and a reason for reprints. */
    public record PrintRequest(@Nullable String templateCode, @Nullable String format, @Nullable List<PrintItem> items,
                               @Nullable String reason) { }

    public record Printed(UUID jobId, String filename, String contentType, byte[] content) { }

    private record Tp(int seq, String label, LocalDate pullDate, int unitsPlanned, String status) { }

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final SchedulePlanner planner;
    private final AuditService audit;
    private final Access access;

    LabelService(JdbcClient jdbc, StudyService studies, SchedulePlanner planner, AuditService audit, Access access) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.planner = planner;
        this.audit = audit;
        this.access = access;
    }

    @RequirePermission("label.print")
    @Transactional(readOnly = true)
    public LabelOptions options(UUID studyId) {
        StudyDetails d = studies.get(studyId);          // 404 when not visible
        StudySummary s = d.study();
        access.requireAt("label.print", s.siteId());
        Map<String, Integer> printed = printedCopies(studyId);
        List<LabelTimepoint> tps = timepoints(d).stream()
                .map(t -> {
                    String barcode = SampleBarcode.of(s.studyCode(), t.seq());
                    return new LabelTimepoint(t.seq(), t.label(), t.pullDate(), t.unitsPlanned(), t.status(), barcode,
                            printed.getOrDefault(barcode, 0));
                })
                .toList();
        List<Template> templates = jdbc.sql("""
                SELECT code, name, barcode_symbology FROM app.label_template
                 WHERE status = 'ACTIVE' AND deleted_at IS NULL AND code IN ('STD_2D', 'STD_1D', 'LARGE_2D')
                 ORDER BY CASE code WHEN 'STD_2D' THEN 1 WHEN 'STD_1D' THEN 2 ELSE 3 END
                """)
            .query((rs, _) -> new Template(rs.getString("code"), rs.getString("name"),
                    rs.getString("barcode_symbology")))
            .list();
        boolean required = jdbc.sql("""
                SELECT value #>> '{}' FROM app.tenant_setting
                 WHERE setting_key = 'labels.required_for_study_approval' AND deleted_at IS NULL
                   AND (site_id IS NULL OR site_id = ?)
                 ORDER BY site_id NULLS LAST LIMIT 1
                """)
            .param(s.siteId()).query(String.class).optional().map("true"::equals).orElse(false);
        return new LabelOptions(templates, tps, jobs(studyId), required, !hasSchedule(s.status()));
    }

    @RequirePermission("label.print")
    @Transactional
    public Printed print(UUID studyId, PrintRequest in) {
        StudyDetails d = studies.get(studyId);
        StudySummary s = d.study();
        access.requireAt("label.print", s.siteId());
        if (s.status().equals("TERMINATED")) {
            throw ApiException.invalidState(s.status(), "PRINT_LABELS");
        }
        LabelRenderer.Template template = template(in.templateCode());
        LabelRenderer.Format format = format(in.format());
        UUID templateId = jdbc.sql("SELECT id FROM app.label_template WHERE code = ? AND deleted_at IS NULL")
                .param(template.name()).query(UUID.class).optional()
                .orElseThrow(() -> invalid("templateCode", "UNKNOWN", "no such label template"));

        Map<Integer, Tp> bySeq = new HashMap<>();
        timepoints(d).forEach(t -> bySeq.put(t.seq(), t));
        List<PrintItem> requested = in.items();
        List<PrintItem> items = requested == null ? List.of() : requested;
        if (items.isEmpty()) {
            throw invalid("items", "REQUIRED", "choose the time points to label");
        }
        Map<String, Integer> before = printedCopies(studyId);
        String fill = d.fillUnitCode();
        String container = fill == null ? "—" : fill;
        List<LabelRenderer.Label> labels = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        List<String> barcodes = new ArrayList<>();
        boolean reprint = false;
        for (int i = 0; i < items.size(); i++) {
            PrintItem item = items.get(i);
            Integer seq = item.seq();
            Tp tp = seq == null ? null : bySeq.get(seq);
            if (tp == null) {
                throw invalid("items[" + i + "].seq", "UNKNOWN", "not a time point of this study");
            }
            Integer asked = item.copies();
            int copies = asked == null ? Math.max(1, tp.unitsPlanned()) : asked;
            if (copies < 1 || copies > MAX_COPIES) {
                throw invalid("items[" + i + "].copies", "OUT_OF_RANGE", "1 to " + MAX_COPIES + " labels");
            }
            String barcode = SampleBarcode.of(s.studyCode(), tp.seq());
            if (barcodes.contains(barcode)) {
                throw invalid("items[" + i + "].seq", "DUPLICATE", "the same time point twice");
            }
            barcodes.add(barcode);
            reprint |= before.containsKey(barcode);
            for (int c = 1; c <= copies; c++) {
                labels.add(new LabelRenderer.Label(barcode, s.studyCode(), s.productCode(), s.productName(),
                        s.lotNumber(), s.conditionLabel(), d.storageLocationCode() + " · " + d.storageLocationLabel(),
                        tp.label(), DAY.format(tp.pullDate()), container,
                        s.specNumber() + " v" + s.specVersionNo(), c + "/" + copies));
            }
            lines.add("{\"seq\":" + tp.seq() + ",\"label\":" + json(tp.label()) + ",\"barcode\":" + json(barcode)
                    + ",\"copies\":" + copies + "}");
        }
        if (labels.size() > MAX_LABELS) {
            throw invalid("items", "TOO_MANY", "at most " + MAX_LABELS + " labels per print");
        }
        String reason = null;
        if (reprint) {
            access.requireAt("label.reprint", s.siteId());
            String given = in.reason();
            String r = given == null ? "" : given.trim();
            if (r.length() < 3) {
                throw invalid("reason", "REPRINT_REASON",
                        "these labels were printed before: say why they are reprinted");
            }
            reason = r.length() > 1000 ? r.substring(0, 1000) : r;
        }

        byte[] content = LabelRenderer.render(template, format, labels, "Labels " + s.studyCode());
        String sha256 = sha256(content);
        UUID jobId = UUID.randomUUID();
        CurrentUser me = CurrentUserHolder.require();
        audit.open("label.print");
        String details = "{\"format\":" + json(format.name()) + ",\"template\":" + json(template.name())
                + ",\"sha256\":" + json(sha256) + ",\"labels\":[" + String.join(",", lines) + "]}";
        jdbc.sql("""
                INSERT INTO app.label_print_job (tenant_id, id, created_by, study_id, label_template_id, reprint,
                                                 reason, label_count, details)
                VALUES (app.current_tenant(), ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """)
            .params(Arrays.asList(jobId, me.userId(), studyId, templateId, reprint, reason, labels.size(),
                    details))
            .update();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(reprint ? "LABEL_REPRINT" : "LABEL_PRINT", "STUDY", studyId, null,
                        s.studyCode(), s.siteId(), List.of(
                                new FieldChange("labels.template", null, template.name()),
                                new FieldChange("labels.format", null, format.name()),
                                new FieldChange("labels.count", null, (long) labels.size()),
                                new FieldChange("labels.barcodes", null, String.join(", ", barcodes)),
                                new FieldChange("labels.sha256", null, sha256)),
                        null, reason, null));
        String filename = "labels-" + s.studyCode() + "-" + template.name().toLowerCase(Locale.ROOT) + "."
                + format.extension;
        return new Printed(jobId, filename, format.contentType, content);
    }

    // ------------------------------------------------------------------ helpers

    private static boolean hasSchedule(String status) {
        return Set.of("APPROVED", "COMPLETED", "TERMINATED").contains(status);
    }

    /** Stored time points once approved (not cancelled); before that, the protocol's planned ones. */
    private List<Tp> timepoints(StudyDetails d) {
        StudySummary s = d.study();
        if (hasSchedule(s.status())) {
            return jdbc.sql("""
                    SELECT seq, COALESCE(label, '') AS label, scheduled_date, units_planned, status
                      FROM app.study_timepoint
                     WHERE study_id = ? AND deleted_at IS NULL AND status <> 'CANCELLED'
                     ORDER BY seq
                    """)
                .param(s.id())
                .query((rs, _) -> new Tp(rs.getInt("seq"), rs.getString("label"),
                        rs.getObject("scheduled_date", LocalDate.class), rs.getInt("units_planned"),
                        rs.getString("status")))
                .list();
        }
        List<SchedulePlanner.Planned> planned = planner.plan(s.protocolVersionId(), s.siteId(), s.onStabilityDate());
        List<Tp> out = new ArrayList<>();
        for (int seq = 0; seq < planned.size(); seq++) {
            SchedulePlanner.Planned p = planned.get(seq);
            out.add(new Tp(seq, p.label(), p.date().scheduledDate(), p.source().unitsPlanned(), "PLANNED"));
        }
        return out;
    }

    /** Labels printed so far per barcode. */
    private Map<String, Integer> printedCopies(UUID studyId) {
        Map<String, Integer> out = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT l ->> 'barcode' AS barcode, SUM((l ->> 'copies')::int) AS copies
                  FROM app.label_print_job j, jsonb_array_elements(j.details -> 'labels') AS l
                 WHERE j.study_id = ? AND j.deleted_at IS NULL
                 GROUP BY l ->> 'barcode'
                """)
            .param(studyId)
            .query(rs -> {
                out.put(rs.getString("barcode"), rs.getInt("copies"));
            });
        return out;
    }

    private List<PrintJob> jobs(UUID studyId) {
        return jdbc.sql("""
                SELECT j.id, j.created_at, COALESCE(u.display_name, u.username, '?') AS printed_by, t.code,
                       j.details ->> 'format' AS format, j.label_count, j.reprint, j.reason,
                       j.details ->> 'sha256' AS sha256,
                       (SELECT string_agg(l ->> 'barcode', ',' ORDER BY (l ->> 'seq')::int)
                          FROM jsonb_array_elements(j.details -> 'labels') AS l) AS barcodes
                  FROM app.label_print_job j
                  JOIN app.label_template t ON t.tenant_id = j.tenant_id AND t.id = j.label_template_id
                  LEFT JOIN app.app_user u ON u.tenant_id = j.tenant_id AND u.id = j.created_by
                 WHERE j.study_id = ? AND j.deleted_at IS NULL
                 ORDER BY j.created_at DESC
                """)
            .param(studyId)
            .query((rs, _) -> {
                String list = rs.getString("barcodes");
                return new PrintJob(rs.getObject("id", UUID.class), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getString("printed_by"), rs.getString("code"), rs.getString("format"),
                        rs.getInt("label_count"), rs.getBoolean("reprint"), rs.getString("reason"),
                        list == null ? List.of() : List.of(list.split(",")), rs.getString("sha256"));
            })
            .list();
    }

    private static LabelRenderer.Template template(@Nullable String code) {
        try {
            return LabelRenderer.Template.of(code == null ? "STD_2D" : code);
        } catch (IllegalArgumentException e) {
            throw invalid("templateCode", "UNKNOWN", "STD_2D, STD_1D or LARGE_2D");
        }
    }

    private static LabelRenderer.Format format(@Nullable String format) {
        try {
            return LabelRenderer.Format.valueOf(format == null ? "PDF_LABELS" : format.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("format", "UNKNOWN", "PDF_LABELS, PDF_SHEET or ZPL");
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A JSON string literal. */
    private static String json(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    private static ApiException invalid(String field, String code, String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
