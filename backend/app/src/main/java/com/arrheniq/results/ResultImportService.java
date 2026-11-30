package com.arrheniq.results;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.kernel.security.SiteScope;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Results import from CSV or XLSX (URS-RES-007): a template with the open results of the user's time points in
 * testing; an upload that is validated row by row into a preview (the file is kept with its SHA-256); applying the
 * preview, which saves every valid row as a draft through results entry (parsing, reportable value, flags, audit),
 * all or nothing; or cancelling it. Rows are matched by study, time point and test code; each row gives the
 * replicates (blank cells clear them), the test date, the reference and optionally the analyst (user name).
 * Imported results are submitted for review on the results page like any draft.
 */
@Service
public class ResultImportService {

    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final String STUDY = "Study";
    static final String TIMEPOINT = "Time point";
    static final String TEST_CODE = "Test code";
    static final String TEST = "Test";
    static final String UNIT = "Unit";
    static final String SPECIFICATION = "Specification";
    static final String REPLICATE = "Replicate ";
    static final String TEST_DATE = "Test date";
    static final String REFERENCE = "Reference";
    static final String ANALYST = "Analyst";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Upload(@Nullable String fileName, @Nullable String content) { }

    /** A row of the preview: what it will save, or why it is rejected. */
    public record PreviewRow(int line, String study, String timepoint, String testCode, @Nullable String testName,
                             @Nullable UUID resultId, @Nullable UUID timepointId, @Nullable Long version,
                             List<String> replicates, @Nullable LocalDate testDate, @Nullable String reference,
                             @Nullable UUID analystId, @Nullable String analystName, @Nullable String reportable,
                             boolean oos, boolean alert, boolean oot, boolean replacesDraft, List<String> errors) { }

    /** The stored preview. */
    public record Report(List<String> fileErrors, List<PreviewRow> rows) { }

    /** An import with its preview. */
    public record Job(UUID id, long version, String fileName, String sha256, String status, int rowsTotal,
                      int rowsValid, int rowsRejected, OffsetDateTime createdAt, String createdBy,
                      @Nullable OffsetDateTime appliedAt, List<String> fileErrors, List<PreviewRow> rows) { }

    /** A template file. */
    public record Template(String filename, String contentType, byte[] content) { }

    private record Target(UUID resultId, long version, String status, UUID timepointId, String timepointStatus,
                          String label, UUID studyId, String studyCode, String studyStatus, UUID siteId,
                          String siteCode, String testCode, String testName, String format, int replicates,
                          @Nullable Integer decimals, int entered) { }

    private final JdbcClient jdbc;
    private final ResultEntryService entry;
    private final ResultRules rules;
    private final AuditService audit;

    ResultImportService(JdbcClient jdbc, ResultEntryService entry, ResultRules rules, AuditService audit) {
        this.jdbc = jdbc;
        this.entry = entry;
        this.rules = rules;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ template

    /**
     * The template: one row per open result (planned or draft) of the user's time points in testing, drafts filled
     * in; rejected results come back as open; {@code studyId} narrows it to one study. {@code format}: csv or xlsx.
     */
    @RequirePermission("result.import")
    @Transactional(readOnly = true)
    public Template template(@Nullable String format, @Nullable UUID studyId) {
        String f = format == null ? "xlsx" : format.toLowerCase(Locale.ROOT);
        if (!f.equals("csv") && !f.equals("xlsx")) {
            throw invalid("format", "INVALID_VALUE", "csv or xlsx");
        }
        SiteScope scope = CurrentUserHolder.require().grants().scopeOf("result.enter");
        List<Object> params = new ArrayList<>();
        String filter = "";
        if (!scope.allSites()) {
            filter += " AND s.site_id = ANY (CAST(? AS uuid[]))";
            params.add(scope.siteIds().stream().map(UUID::toString).toArray(String[]::new));
        }
        if (studyId != null) {
            filter += " AND s.id = ?";
            params.add(studyId);
        }
        record Open(UUID id, String study, String label, String code, String name, @Nullable String unit,
                    @Nullable String lower, @Nullable String upper, @Nullable String text, int replicates,
                    @Nullable LocalDate testDate, @Nullable String reference, @Nullable String analyst) { }
        List<Open> open = jdbc.sql("""
                SELECT r.id, s.study_code, COALESCE(t.label, '') AS label, m.code, st.display_name, st.unit_code,
                       CAST(st.lower_limit AS text) AS lower_limit, CAST(st.upper_limit AS text) AS upper_limit,
                       st.text_limit, st.replicates, r.test_date, r.reference, u.username AS analyst
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                  JOIN app.test_method m ON m.tenant_id = st.tenant_id AND m.id = st.test_method_id
                  LEFT JOIN app.app_user u ON u.tenant_id = r.tenant_id AND u.id = r.analyst_user_id
                 WHERE r.deleted_at IS NULL AND r.required AND r.status IN ('PLANNED', 'IN_PROGRESS', 'REJECTED')
                   AND t.deleted_at IS NULL AND t.status = 'IN_TESTING'
                   AND s.deleted_at IS NULL AND s.status = 'APPROVED'
                """ + filter + " ORDER BY s.study_code, t.seq, st.sort_order, st.display_name LIMIT "
                        + ImportTable.MAX_ROWS)
            .params(params)
            .query((rs, _) -> new Open(rs.getObject("id", UUID.class), rs.getString("study_code"),
                    rs.getString("label"), rs.getString("code"), rs.getString("display_name"),
                    rs.getString("unit_code"), rs.getString("lower_limit"), rs.getString("upper_limit"),
                    rs.getString("text_limit"), rs.getInt("replicates"), rs.getObject("test_date", LocalDate.class),
                    rs.getString("reference"), rs.getString("analyst")))
            .list();
        Map<UUID, Map<Integer, String>> drafts = new HashMap<>();
        if (!open.isEmpty()) {
            jdbc.sql("""
                    SELECT test_result_id, replicate_no, raw_input FROM app.result_replicate
                     WHERE test_result_id = ANY (CAST(? AS uuid[])) AND deleted_at IS NULL
                    """)
                .param(open.stream().map(o -> o.id().toString()).toArray(String[]::new))
                .query(rs -> {
                    drafts.computeIfAbsent(rs.getObject("test_result_id", UUID.class), _ -> new HashMap<>())
                            .put(rs.getInt("replicate_no"), Objects.requireNonNullElse(rs.getString("raw_input"), ""));
                });
        }
        int width = 1;
        for (Open o : open) {
            width = Math.max(width, o.replicates());
        }
        List<String> headers = new ArrayList<>(List.of(STUDY, TIMEPOINT, TEST_CODE, TEST, UNIT, SPECIFICATION));
        for (int i = 1; i <= width; i++) {
            headers.add(REPLICATE + i);
        }
        headers.addAll(List.of(TEST_DATE, REFERENCE, ANALYST));
        List<List<String>> rows = new ArrayList<>();
        for (Open o : open) {
            List<String> row = new ArrayList<>();
            row.add(o.study());
            row.add(o.label());
            row.add(o.code());
            row.add(o.name());
            row.add(Objects.requireNonNullElse(o.unit(), ""));
            row.add(spec(o.lower(), o.upper(), o.text()));
            Map<Integer, String> draft = drafts.getOrDefault(o.id(), Map.of());
            for (int i = 1; i <= width; i++) {
                row.add(i > o.replicates() ? "n/a" : draft.getOrDefault(i, ""));
            }
            row.add(o.testDate() == null ? "" : o.testDate().toString());
            row.add(o.reference() == null ? "" : o.reference());
            row.add(o.analyst() == null ? "" : o.analyst());
            rows.add(row);
        }
        String name = "results-template-" + LocalDate.now(ZoneOffset.UTC);
        return f.equals("csv")
                ? new Template(name + ".csv", "text/csv; charset=UTF-8", ImportTable.writeCsv(headers, rows))
                : new Template(name + ".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        ImportTable.writeXlsx("Results", headers, rows));
    }

    private static String spec(@Nullable String lower, @Nullable String upper, @Nullable String text) {
        if (text != null) {
            return text;
        }
        if (lower != null && upper != null) {
            return lower + " – " + upper;
        }
        if (lower != null) {
            return "≥ " + lower;
        }
        return upper != null ? "≤ " + upper : "";
    }

    // ------------------------------------------------------------------ upload and preview

    /** Uploads a file (base64) and validates it into a preview; nothing is saved to results yet. */
    @RequirePermission("result.import")
    @Transactional
    public Job upload(Upload in) {
        String fileName = in.fileName() == null ? "" : in.fileName().trim();
        if (fileName.isEmpty() || fileName.length() > 255) {
            throw invalid("fileName", "REQUIRED", "the file name (at most 255 characters)");
        }
        byte[] content;
        try {
            content = Base64.getDecoder().decode(in.content() == null ? "" : in.content());
        } catch (IllegalArgumentException e) {
            throw invalid("content", "INVALID_VALUE", "the file content, base64-encoded");
        }
        if (content.length == 0) {
            throw invalid("content", "REQUIRED", "the file is empty");
        }
        if (content.length > MAX_BYTES) {
            throw invalid("content", "TOO_LARGE", "at most 5 MB");
        }
        Report report;
        try {
            report = validate(ImportTable.read(fileName, content, List.of(TEST_DATE)));
        } catch (ImportTable.FormatException e) {
            report = new Report(List.of(e.getMessage()), List.of());
        }
        int total = report.rows().size();
        int valid = (int) report.rows().stream().filter(r -> r.errors().isEmpty()).count();
        String sha = HexFormat.of().formatHex(sha256(content));
        UUID id = UUID.randomUUID();
        UUID me = CurrentUserHolder.require().userId();
        audit.open("result.import.upload");
        jdbc.sql("""
                INSERT INTO app.import_job (tenant_id, id, created_by, origin, import_type, file_name, object_key,
                                            sha256, status, rows_total, rows_valid, rows_rejected,
                                            validation_report, content)
                VALUES (app.current_tenant(), ?, ?, 'IMPORT', 'RESULTS', ?, 'db', ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                """)
            .params(id, me, fileName, sha256(content), report.fileErrors().isEmpty() ? "VALIDATED" : "REJECTED",
                    total, valid, total - valid, JSON.writeValueAsString(report), content)
            .update();
        record(id, "IMPORT_UPLOAD", List.of(
                new FieldChange("file", null, fileName),
                new FieldChange("sha256", null, sha),
                new FieldChange("rows", null, total + " (" + valid + " valid, " + (total - valid) + " rejected)")));
        return get(id);
    }

    /** Validates every row; rejected rows say why. */
    private Report validate(ImportTable table) {
        List<String> fileErrors = new ArrayList<>();
        int study = table.column(STUDY);
        int timepoint = table.column(TIMEPOINT);
        int testCode = table.column(TEST_CODE);
        int testDate = table.column(TEST_DATE);
        int reference = table.column(REFERENCE);
        int analyst = table.column(ANALYST);
        List<Integer> replicateColumns = new ArrayList<>();
        for (int i = 1; table.column(REPLICATE + i) >= 0; i++) {
            replicateColumns.add(table.column(REPLICATE + i));
        }
        for (String required : List.of(STUDY, TIMEPOINT, TEST_CODE, REPLICATE + 1)) {
            if (table.column(required) < 0) {
                fileErrors.add("the column “" + required + "” is missing (use the template)");
            }
        }
        if (table.rows().isEmpty()) {
            fileErrors.add("the file has no rows");
        }
        if (!fileErrors.isEmpty()) {
            return new Report(fileErrors, List.of());
        }

        Set<String> codes = new LinkedHashSet<>();
        for (ImportTable.Row row : table.rows()) {
            codes.add(row.get(study).toUpperCase(Locale.ROOT));
        }
        Map<String, Target> targets = targets(codes);
        Set<String> knownStudies = new HashSet<>();
        for (Target t : targets.values()) {
            knownStudies.add(t.studyCode().toUpperCase(Locale.ROOT));
        }
        CurrentUser me = CurrentUserHolder.require();
        SiteScope enterScope = me.grants().scopeOf("result.enter");
        Map<String, Integer> seen = new HashMap<>();
        Map<String, @Nullable UUID> analysts = new HashMap<>();
        List<PreviewRow> rows = new ArrayList<>();
        for (ImportTable.Row row : table.rows()) {
            List<String> errors = new ArrayList<>();
            String s = row.get(study);
            String tp = row.get(timepoint);
            String code = row.get(testCode);
            String key = (s + "|" + tp + "|" + code).toUpperCase(Locale.ROOT);
            Target t = targets.get(key);
            if (s.isEmpty() || tp.isEmpty() || code.isEmpty()) {
                errors.add("study, time point and test code are required");
            } else if (!knownStudies.contains(s.toUpperCase(Locale.ROOT))) {
                errors.add("study " + s + " not found at your sites");
            } else if (t == null) {
                errors.add("no test " + code + " planned at time point " + tp + " of " + s);
            }
            Integer earlier = seen.putIfAbsent(key, row.line());
            if (earlier != null) {
                errors.add("the same result as line " + earlier);
            }
            List<String> inputs = new ArrayList<>();
            for (int c : replicateColumns) {
                inputs.add(row.get(c));
            }
            List<ResultValue> values = new ArrayList<>();
            List<String> replicates = new ArrayList<>();
            String reportable = null;
            ResultFlags.Flags flags = ResultFlags.Flags.NONE;
            LocalDate date = null;
            String ref = reference < 0 || row.get(reference).isEmpty() ? null : row.get(reference);
            UUID analystId = null;
            String analystName = null;
            if (t != null) {
                if (!t.timepointStatus().equals("IN_TESTING") || !t.studyStatus().equals("APPROVED")) {
                    errors.add("time point " + tp + " isn't in testing");
                } else if (!List.of("PLANNED", "IN_PROGRESS", "REJECTED").contains(t.status())) {
                    errors.add("the result is " + t.status().toLowerCase(Locale.ROOT).replace('_', ' ')
                            + " and can't be changed by an import");
                }
                if (!enterScope.includes(t.siteId())) {
                    errors.add("you don't enter results at site " + t.siteCode());
                }
                for (int i = 0; i < inputs.size(); i++) {
                    String raw = inputs.get(i);
                    if (i >= t.replicates()) {
                        if (!raw.isEmpty() && !raw.equalsIgnoreCase("n/a")) {
                            errors.add("replicate " + (i + 1) + ": " + t.testName() + " has " + t.replicates()
                                    + (t.replicates() == 1 ? " replicate" : " replicates"));
                        }
                        continue;
                    }
                    replicates.add(raw);
                    if (raw.isEmpty()) {
                        continue;
                    }
                    if (raw.length() > 200) {
                        errors.add("replicate " + (i + 1) + ": at most 200 characters");
                        continue;
                    }
                    try {
                        values.add(t.format().equals("TEXT") ? ResultValue.text(raw) : ResultValue.numeric(raw));
                    } catch (IllegalArgumentException e) {
                        errors.add("replicate " + (i + 1) + ": " + e.getMessage());
                    }
                }
                if (values.isEmpty() && replicates.stream().allMatch(String::isEmpty)) {
                    errors.add("no replicates given");
                }
                String dateText = testDate < 0 ? "" : row.get(testDate);
                if (!dateText.isEmpty()) {
                    try {
                        date = LocalDate.parse(dateText);
                        if (date.isAfter(rules.today(t.siteId()))) {
                            errors.add("test date " + date + " is after today at the site");
                        }
                    } catch (DateTimeParseException e) {
                        errors.add("test date “" + dateText + "” isn't a date (YYYY-MM-DD)");
                    }
                }
                if (ref != null && ref.length() > 1000) {
                    errors.add("reference: at most 1000 characters");
                }
                String user = analyst < 0 ? "" : row.get(analyst);
                if (user.isEmpty()) {
                    analystId = me.userId();
                    analystName = me.displayName();
                } else {
                    analystId = analysts.computeIfAbsent(user.toLowerCase(Locale.ROOT), this::userByName);
                    if (analystId == null) {
                        errors.add("analyst “" + user + "” isn't a user");
                    } else if (!analystId.equals(me.userId()) && rules.cannotEnter(analystId, t.siteId())) {
                        errors.add("analyst “" + user + "” doesn't enter results at site " + t.siteCode());
                    }
                    analystName = user;
                }
                if (errors.isEmpty() && !values.isEmpty()) {
                    Reportable r = t.format().equals("TEXT") ? Reportable.text(values)
                            : Reportable.numeric(values, t.decimals());
                    reportable = r.display();
                    if (t.format().equals("NUMERIC")) {
                        flags = rules.flags(t.resultId(), t.studyId(), r, values);
                    }
                }
            }
            rows.add(new PreviewRow(row.line(), s, tp, code, t == null ? null : t.testName(),
                    t == null ? null : t.resultId(), t == null ? null : t.timepointId(),
                    t == null ? null : t.version(), replicates, date, ref, analystId, analystName, reportable,
                    flags.oos(), flags.alert(), flags.oot(), t != null && t.entered() > 0, errors));
        }
        return new Report(List.of(), rows);
    }

    /** Study | time point label | test code (upper case) → the result, for the studies in the file at my sites. */
    private Map<String, Target> targets(Set<String> studyCodes) {
        SiteScope scope = CurrentUserHolder.require().grants().scopeOf("result.view");
        List<Object> params = new ArrayList<>();
        params.add(studyCodes.toArray(String[]::new));
        String siteFilter = "";
        if (!scope.allSites()) {
            siteFilter = " AND s.site_id = ANY (CAST(? AS uuid[]))";
            params.add(scope.siteIds().stream().map(UUID::toString).toArray(String[]::new));
        }
        Map<String, Target> out = new HashMap<>();
        jdbc.sql("""
                SELECT r.id, r.version, r.status, t.id AS timepoint_id, t.status AS timepoint_status,
                       COALESCE(t.label, '') AS label, s.id AS study_id, s.study_code, s.status AS study_status,
                       s.site_id, site.code AS site_code, m.code AS test_code, st.display_name, st.results_format,
                       st.replicates, st.decimals,
                       (SELECT count(*) FROM app.result_replicate x
                         WHERE x.tenant_id = r.tenant_id AND x.test_result_id = r.id AND x.deleted_at IS NULL) AS entered
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.site site ON site.tenant_id = s.tenant_id AND site.id = s.site_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                  JOIN app.test_method m ON m.tenant_id = st.tenant_id AND m.id = st.test_method_id
                 WHERE upper(s.study_code) = ANY (CAST(? AS text[])) AND r.deleted_at IS NULL AND r.required
                   AND t.deleted_at IS NULL AND s.deleted_at IS NULL
                """ + siteFilter)
            .params(params)
            .query(rs -> {
                Target t = new Target(rs.getObject("id", UUID.class), rs.getLong("version"), rs.getString("status"),
                        rs.getObject("timepoint_id", UUID.class), rs.getString("timepoint_status"),
                        rs.getString("label"), rs.getObject("study_id", UUID.class), rs.getString("study_code"),
                        rs.getString("study_status"), rs.getObject("site_id", UUID.class), rs.getString("site_code"),
                        rs.getString("test_code"), rs.getString("display_name"), rs.getString("results_format"),
                        rs.getInt("replicates"), rs.getObject("decimals", Integer.class), rs.getInt("entered"));
                out.put((t.studyCode() + "|" + t.label() + "|" + t.testCode()).toUpperCase(Locale.ROOT), t);
            });
        return out;
    }

    private @Nullable UUID userByName(String username) {
        return jdbc.sql("""
                SELECT id FROM app.app_user
                 WHERE lower(username) = ? AND deleted_at IS NULL AND status <> 'DEACTIVATED'
                """)
            .param(username)
            .query((rs, _) -> Objects.requireNonNull(rs.getObject(1, UUID.class)))
            .optional().orElse(null);
    }

    // ------------------------------------------------------------------ jobs

    /** An import of mine with its preview. */
    @RequirePermission("result.import")
    @Transactional(readOnly = true)
    public Job get(UUID id) {
        return jdbc.sql("""
                SELECT j.id, j.version, j.file_name, j.sha256, j.status, COALESCE(j.rows_total, 0) AS rows_total,
                       COALESCE(j.rows_valid, 0) AS rows_valid, COALESCE(j.rows_rejected, 0) AS rows_rejected,
                       j.created_at, COALESCE(u.display_name, u.username, '') AS created_by_name, j.applied_at,
                       CAST(j.validation_report AS text) AS report
                  FROM app.import_job j
                  LEFT JOIN app.app_user u ON u.tenant_id = j.tenant_id AND u.id = j.created_by
                 WHERE j.id = ? AND j.import_type = 'RESULTS' AND j.created_by = ? AND j.deleted_at IS NULL
                """)
            .params(id, CurrentUserHolder.require().userId())
            .query((rs, _) -> {
                String json = rs.getString("report");
                Report report = json == null ? new Report(List.of(), List.of()) : JSON.readValue(json, Report.class);
                return new Job(rs.getObject("id", UUID.class), rs.getLong("version"), rs.getString("file_name"),
                        HexFormat.of().formatHex(rs.getBytes("sha256")), rs.getString("status"),
                        rs.getInt("rows_total"), rs.getInt("rows_valid"), rs.getInt("rows_rejected"),
                        rs.getObject("created_at", OffsetDateTime.class), rs.getString("created_by_name"),
                        rs.getObject("applied_at", OffsetDateTime.class), report.fileErrors(), report.rows());
            })
            .optional()
            .orElseThrow(() -> ApiException.notFound("Import"));
    }

    /**
     * Applies a preview: every valid row saved as a draft at the version it was previewed at, all or nothing (a
     * result changed since the preview → 409, nothing imported: upload again). Rejected rows are left out.
     */
    @RequirePermission("result.import")
    @Transactional
    public Job apply(UUID id, @Nullable Long expectedVersion) {
        Job job = locked(id, expectedVersion);
        if (job.rowsValid() == 0) {
            throw ApiException.invalidState(job.status(), "APPLY_NOTHING_VALID");
        }
        String source = "Imported from " + job.fileName() + " (import " + id + ")";
        int applied = 0;
        for (PreviewRow row : job.rows()) {
            UUID resultId = row.resultId();
            if (!row.errors().isEmpty() || resultId == null) {
                continue;
            }
            entry.saveImported(resultId, new ResultEntryService.Draft(row.version(), row.replicates(),
                    row.analystId(), row.testDate(), row.reference()), source);
            applied++;
        }
        UUID me = CurrentUserHolder.require().userId();
        audit.open("result.import.apply");
        jdbc.sql("""
                UPDATE app.import_job SET status = 'APPLIED', applied_at = clock_timestamp(), applied_by = ?,
                       version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ?
                """)
            .params(me, me, id).update();
        record(id, "IMPORT_APPLY", List.of(new FieldChange("status", job.status(), "APPLIED"),
                new FieldChange("results", null, String.valueOf(applied))));
        return get(id);
    }

    /** Cancels a preview; nothing is imported. */
    @RequirePermission("result.import")
    @Transactional
    public Job cancel(UUID id, @Nullable Long expectedVersion) {
        Job job = locked(id, expectedVersion);
        UUID me = CurrentUserHolder.require().userId();
        audit.open("result.import.cancel");
        jdbc.sql("""
                UPDATE app.import_job SET status = 'CANCELLED', version = version + 1,
                       updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ?
                """)
            .params(me, id).update();
        record(id, "IMPORT_CANCEL", List.of(new FieldChange("status", job.status(), "CANCELLED")));
        return get(id);
    }

    private Job locked(UUID id, @Nullable Long expectedVersion) {
        jdbc.sql("SELECT id FROM app.import_job WHERE id = ? FOR UPDATE").param(id).query(UUID.class).optional();
        Job job = get(id);
        if (!job.status().equals("VALIDATED")) {
            throw ApiException.invalidState(job.status(), "APPLY");
        }
        if (expectedVersion == null || expectedVersion != job.version()) {
            throw ApiException.versionConflict();
        }
        return job;
    }

    private void record(UUID jobId, String action, List<FieldChange> changes) {
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft(action, "IMPORT_JOB", jobId, null, null, null, changes, null, null, null));
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException invalid(String field, String code, String message) {
        return ApiException.invalid(List.of(new FieldError(field, code, message)));
    }
}
