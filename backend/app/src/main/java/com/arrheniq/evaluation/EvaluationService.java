package com.arrheniq.evaluation;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.api.ApiException.FieldError;
import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.CanonicalJson;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.esign.Signature;
import com.arrheniq.kernel.esign.SignatureService;
import com.arrheniq.kernel.security.Access;
import com.arrheniq.kernel.security.AuthenticatedOnly;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.kernel.security.ReauthEvidence;
import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.kernel.security.SiteScope;
import com.fasterxml.jackson.annotation.JsonRawValue;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Statistical evaluations (URS-EVA-001..006, URS-EVA-010). An evaluation takes the approved numeric results of one
 * test for one or more studies (batches) of a product under one storage condition, sends them to the statistics
 * engine and stores, immutably, what was evaluated (input snapshot and its SHA-256), with which algorithm and
 * version, and what came out (output and its SHA-256), or the engine's explicit errors (FAILED, URS-EVA-004).
 * Two modes: ICH Q1E ({@code q1e.shelf-life}: regression or poolability, extrapolation limit by scenario, proposed
 * shelf life) and eSTAR parity ({@code estar.single-regression} / {@code estar.multiple-regression}, for migrated
 * studies). A statistician or QA ({@code evaluation.sign}, not whoever ran it) signs a completed evaluation.
 */
@Service
public class EvaluationService {

    static final String RECORD_TYPE = "EVALUATION";
    private static final BigDecimal DAYS_PER_MONTH = new BigDecimal("30.4375");

    /** The engine's status: reachable, and its algorithms; or why not. */
    public record EngineStatus(boolean available, List<StatsClient.Algorithm> algorithms, String message) { }

    /** A product, test and condition with approved results to evaluate. */
    public record Choice(UUID productId, String productCode, String productName, UUID testMethodId, String testCode,
                         String testName, String conditionCode, String conditionLabel, int studies, int results) { }

    /** A study's approved results of the test: the batch of an evaluation. */
    public record StudyData(UUID studyId, String studyCode, String lotNumber, String siteCode,
                            @Nullable BigDecimal lowerLimit, @Nullable BigDecimal upperLimit, @Nullable String unit,
                            List<Point> points) { }

    public record Point(BigDecimal time, BigDecimal value, String label) { }

    /** What to evaluate and how. {@code mode}: Q1E or ESTAR. The scenario fields are for Q1E. */
    public record Run(@Nullable UUID productId, @Nullable UUID testMethodId, @Nullable String conditionCode,
                      @Nullable List<UUID> studyIds, @Nullable String mode, @Nullable String title,
                      @Nullable String storage, @Nullable Boolean acceleratedSignificantChange,
                      @Nullable Boolean intermediateSignificantChange, @Nullable Boolean longTermLittleChange,
                      @Nullable Boolean statisticalAnalysis) { }

    /** An evaluation as listed. */
    public record Summary(UUID id, String title, String type, String algorithm, boolean parityMode, String status,
                          @Nullable String productCode, @Nullable String testName, @Nullable String conditionCode,
                          String lots, OffsetDateTime createdAt, String createdBy, @Nullable String signedBy) { }

    /** An evaluation with its input, output and signature. */
    public record Details(UUID id, long version, String title, String type, String algorithm, String algorithmVersion,
                          boolean parityMode, String status, @Nullable String productCode,
                          @Nullable String productName, @Nullable String testName, @Nullable String conditionCode,
                          List<Lot> studies, @JsonRawValue String input, String inputHash,
                          @JsonRawValue @Nullable String output, @Nullable String outputHash,
                          @JsonRawValue @Nullable String errors, OffsetDateTime createdAt, String createdBy,
                          List<Signature> signatures, boolean canSign) { }

    public record Lot(UUID studyId, String studyCode, String lotNumber) { }

    private record Selected(UUID studyId, UUID siteId) { }

    private final JdbcClient jdbc;
    private final StatsClient stats;
    private final AuditService audit;
    private final SignatureService signatures;
    private final Access access;

    EvaluationService(JdbcClient jdbc, StatsClient stats, AuditService audit, SignatureService signatures,
                      Access access) {
        this.jdbc = jdbc;
        this.stats = stats;
        this.audit = audit;
        this.signatures = signatures;
        this.access = access;
    }

    @RequirePermission("evaluation.run")
    public EngineStatus engine() {
        try {
            List<StatsClient.Algorithm> algorithms = stats.algorithms();
            return new EngineStatus(true, algorithms, algorithms.size() + " algorithms available");
        } catch (ApiException e) {
            return new EngineStatus(false, List.of(), "The statistics engine is not available");
        }
    }

    // ------------------------------------------------------------------ choosing the data

    /** Products, tests and conditions with approved numeric results at the user's sites. */
    @RequirePermission("evaluation.run")
    @Transactional(readOnly = true)
    public List<Choice> choices() {
        Scope scope = runScope();
        return jdbc.sql("""
                SELECT p.id AS product_id, p.code AS product_code, p.name AS product_name, m.id AS test_method_id,
                       m.code AS test_code, MIN(st.display_name) AS test_name, s.condition_code,
                       COALESCE(MIN(cond.label), s.condition_code) AS condition_label,
                       COUNT(DISTINCT s.id) AS studies, COUNT(*) AS results
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.product p ON p.tenant_id = s.tenant_id AND p.id = s.product_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                  JOIN app.test_method m ON m.tenant_id = st.tenant_id AND m.id = st.test_method_id
                  LEFT JOIN LATERAL (SELECT dv.label FROM app.dictionary_value dv
                                       JOIN app.dictionary d ON d.tenant_id = dv.tenant_id AND d.id = dv.dictionary_id
                                      WHERE d.code = 'STORAGE_CONDITION' AND dv.code = s.condition_code
                                        AND (dv.site_id IS NULL OR dv.site_id = s.site_id) AND dv.deleted_at IS NULL
                                      ORDER BY dv.site_id NULLS LAST LIMIT 1) cond ON true
                 WHERE r.status = 'APPROVED' AND r.reportable_numeric IS NOT NULL AND r.deleted_at IS NULL
                   AND t.deleted_at IS NULL AND s.deleted_at IS NULL AND st.results_format = 'NUMERIC'
                """ + scope.filter() + """
                 GROUP BY p.id, p.code, p.name, m.id, m.code, s.condition_code
                 ORDER BY p.code, MIN(st.sort_order), m.code, s.condition_code
                """)
            .params(scope.params())
            .query((rs, _) -> new Choice(rs.getObject("product_id", UUID.class), rs.getString("product_code"),
                    rs.getString("product_name"), rs.getObject("test_method_id", UUID.class),
                    rs.getString("test_code"), rs.getString("test_name"), rs.getString("condition_code"),
                    rs.getString("condition_label"), rs.getInt("studies"), rs.getInt("results")))
            .list();
    }

    /** The approved results of the test under the condition, per study (batch), with the specification limits. */
    @RequirePermission("evaluation.run")
    @Transactional(readOnly = true)
    public List<StudyData> data(UUID productId, UUID testMethodId, String conditionCode) {
        Scope scope = runScope();
        record Row(UUID studyId, String studyCode, String lotNumber, String siteCode, @Nullable BigDecimal lower,
                   @Nullable BigDecimal upper, @Nullable String unit, BigDecimal time, BigDecimal value,
                   String label) { }
        List<Object> params = new ArrayList<>(List.of(productId, testMethodId, conditionCode));
        params.addAll(scope.params());
        List<Row> rows = jdbc.sql("""
                SELECT s.id AS study_id, s.study_code, s.lot_number, site.code AS site_code, st.lower_limit,
                       st.upper_limit, st.unit_code, t.value, t.unit, COALESCE(t.label, '') AS label,
                       r.reportable_numeric
                  FROM app.test_result r
                  JOIN app.study_timepoint t ON t.tenant_id = r.tenant_id AND t.id = r.study_timepoint_id
                  JOIN app.study s ON s.tenant_id = t.tenant_id AND s.id = t.study_id
                  JOIN app.site site ON site.tenant_id = s.tenant_id AND site.id = s.site_id
                  JOIN app.spec_test st ON st.tenant_id = r.tenant_id AND st.id = r.spec_test_id
                 WHERE s.product_id = ? AND st.test_method_id = ? AND s.condition_code = ?
                   AND r.status = 'APPROVED' AND r.reportable_numeric IS NOT NULL AND r.deleted_at IS NULL
                   AND t.deleted_at IS NULL AND s.deleted_at IS NULL
                """ + scope.filter() + " ORDER BY s.lot_number, s.study_code, t.seq")
            .params(params)
            .query((rs, _) -> new Row(rs.getObject("study_id", UUID.class), rs.getString("study_code"),
                    rs.getString("lot_number"), rs.getString("site_code"), rs.getBigDecimal("lower_limit"),
                    rs.getBigDecimal("upper_limit"), rs.getString("unit_code"),
                    months(rs.getBigDecimal("value"), rs.getString("unit")), rs.getBigDecimal("reportable_numeric"),
                    rs.getString("label")))
            .list();
        Map<UUID, StudyData> out = new LinkedHashMap<>();
        for (Row r : rows) {
            StudyData d = out.computeIfAbsent(r.studyId(), _ -> new StudyData(r.studyId(), r.studyCode(),
                    r.lotNumber(), r.siteCode(), r.lower(), r.upper(), r.unit(), new ArrayList<>()));
            d.points().add(new Point(r.time(), r.value(), r.label()));
        }
        return new ArrayList<>(out.values());
    }

    /** A time point's age in months: months as is, weeks and days at 30.4375 days a month (6 decimals). */
    static BigDecimal months(BigDecimal value, String unit) {
        return switch (unit) {
            case "MONTH" -> value.stripTrailingZeros();
            case "WEEK" -> value.multiply(BigDecimal.valueOf(7)).divide(DAYS_PER_MONTH, 6, RoundingMode.HALF_UP)
                    .stripTrailingZeros();
            default -> value.divide(DAYS_PER_MONTH, 6, RoundingMode.HALF_UP).stripTrailingZeros();
        };
    }

    // ------------------------------------------------------------------ running

    /**
     * Runs an evaluation and stores it: COMPLETED with the output, or FAILED with the engine's reasons (both are
     * kept, so a refusal is on record too). An unreachable engine stores nothing (503).
     */
    @RequirePermission("evaluation.run")
    @Transactional
    public Details run(Run in) {
        List<FieldError> errors = new ArrayList<>();
        UUID productId = in.productId();
        UUID testMethodId = in.testMethodId();
        String condition = in.conditionCode();
        List<UUID> studyIds = in.studyIds() == null ? List.of() : new ArrayList<>(new LinkedHashSet<>(in.studyIds()));
        String mode = in.mode() == null ? "Q1E" : in.mode();
        if (productId == null) {
            errors.add(new FieldError("productId", "REQUIRED", "the product"));
        }
        if (testMethodId == null) {
            errors.add(new FieldError("testMethodId", "REQUIRED", "the test"));
        }
        if (condition == null || condition.isBlank()) {
            errors.add(new FieldError("conditionCode", "REQUIRED", "the storage condition"));
        }
        if (studyIds.isEmpty()) {
            errors.add(new FieldError("studyIds", "REQUIRED", "at least one study (batch)"));
        }
        if (!List.of("Q1E", "ESTAR").contains(mode)) {
            errors.add(new FieldError("mode", "INVALID_VALUE", "Q1E or ESTAR"));
        }
        String title = in.title() == null ? null : in.title().trim();
        if (title != null && title.length() > 200) {
            errors.add(new FieldError("title", "TOO_LONG", "at most 200 characters"));
        }
        if (!errors.isEmpty() || productId == null || testMethodId == null || condition == null) {
            throw ApiException.invalid(errors);
        }

        Map<UUID, StudyData> available = new LinkedHashMap<>();
        for (StudyData d : data(productId, testMethodId, condition)) {
            available.put(d.studyId(), d);
        }
        List<StudyData> chosen = new ArrayList<>();
        for (UUID id : studyIds) {
            StudyData d = available.get(id);
            if (d == null) {
                throw ApiException.invalid(List.of(new FieldError("studyIds", "NOT_AVAILABLE",
                        "a study has no approved results of this test under this condition at your sites")));
            }
            chosen.add(d);
        }
        Set<String> limits = new TreeSet<>();
        for (StudyData d : chosen) {
            limits.add(d.lowerLimit() + "|" + d.upperLimit());
        }
        if (limits.size() > 1) {
            throw ApiException.invalid(List.of(new FieldError("studyIds", "DIFFERENT_LIMITS",
                    "the studies use different specification limits for this test: evaluate them separately")));
        }
        List<Selected> selected = selected(studyIds);
        Set<UUID> sites = new LinkedHashSet<>();
        selected.forEach(s -> sites.add(s.siteId()));
        if (sites.size() != 1) {
            throw ApiException.invalid(List.of(new FieldError("studyIds", "DIFFERENT_SITES",
                    "the studies must be at one site")));
        }
        UUID siteId = sites.iterator().next();
        access.requireAt("evaluation.run", siteId);

        StudyData first = chosen.getFirst();
        Map<String, @Nullable Object> input = new LinkedHashMap<>();
        List<Map<String, Object>> batches = new ArrayList<>();
        for (StudyData d : chosen) {
            List<Map<String, Object>> points = new ArrayList<>();
            for (Point p : d.points()) {
                points.add(Map.of("time", p.time(), "value", p.value()));
            }
            batches.add(Map.of("id", d.lotNumber(), "points", points));
        }
        input.put("batches", batches);
        if (first.lowerLimit() != null) {
            input.put("lowerLimit", first.lowerLimit());
        }
        if (first.upperLimit() != null) {
            input.put("upperLimit", first.upperLimit());
        }
        String algorithm;
        String type;
        if (mode.equals("ESTAR")) {
            algorithm = chosen.size() == 1 ? "estar.single-regression@1.0.0" : "estar.multiple-regression@1.0.0";
            type = chosen.size() == 1 ? "SINGLE_REGRESSION" : "POOLABILITY";
        } else {
            algorithm = "q1e.shelf-life@1.0.0";
            type = "SHELF_LIFE";
            input.put("storage", in.storage());
            input.put("acceleratedSignificantChange", in.acceleratedSignificantChange());
            input.put("intermediateSignificantChange", in.intermediateSignificantChange());
            input.put("longTermLittleChange", in.longTermLittleChange());
            input.put("statisticalAnalysis", in.statisticalAnalysis());
            input.put("timePoints", protocolMonths(first.studyId()));
        }
        input.values().removeIf(Objects::isNull);

        String status;
        String output = null;
        byte[] outputHash = null;
        String error = null;
        try {
            StatsClient.Answer answer = stats.run(algorithm, input);
            Object plain = plain(answer.output());
            output = CanonicalJson.write(plain);
            outputHash = sha256(output);
            status = "COMPLETED";
        } catch (StatsClient.Refused refused) {
            List<Map<String, @Nullable Object>> issues = new ArrayList<>();
            for (StatsClient.Issue i : refused.issues()) {
                Map<String, @Nullable Object> m = new LinkedHashMap<>();
                m.put("code", i.code());
                m.put("message", i.message());
                m.put("field", i.field());
                issues.add(m);
            }
            error = CanonicalJson.write(issues);
            status = "FAILED";
        }
        String inputJson = CanonicalJson.write(input);
        String lots = String.join(", ", chosen.stream().map(StudyData::lotNumber).toList());
        String name = title != null && !title.isEmpty() ? title
                : testName(testMethodId) + " · " + condition + " · " + lots;
        String[] ref = algorithm.split("@");
        UUID id = UUID.randomUUID();
        CurrentUser me = CurrentUserHolder.require();
        audit.open("evaluation.run");
        jdbc.sql("""
                INSERT INTO app.evaluation (tenant_id, id, created_by, site_id, evaluation_type, title, algorithm_id,
                                            algorithm_version, parity_mode, input_snapshot, input_hash, output,
                                            output_hash, status, error, product_id, test_method_id, condition_code)
                VALUES (app.current_tenant(), ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb), ?, ?,
                        CAST(? AS jsonb), ?, ?, ?)
                """)
            .params(Arrays.asList(id, me.userId(), siteId, type, name, ref[0], ref[1], mode.equals("ESTAR"),
                    inputJson, sha256(inputJson), output, outputHash, status, error, productId, testMethodId,
                    condition))
            .update();
        for (StudyData d : chosen) {
            jdbc.sql("""
                    INSERT INTO app.evaluation_study (tenant_id, id, created_by, evaluation_id, study_id)
                    VALUES (app.current_tenant(), ?, ?, ?, ?)
                    """)
                .params(UUID.randomUUID(), me.userId(), id, d.studyId()).update();
        }
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft("EVALUATION_RUN", RECORD_TYPE, id, 0L, name, siteId, List.of(
                        new FieldChange("algorithm", null, algorithm),
                        new FieldChange("studies", null, lots),
                        new FieldChange("inputHash", null, HexFormat.of().formatHex(sha256(inputJson))),
                        new FieldChange("status", null, status)), null, null, null));
        return get(id);
    }

    /** The month values of the first study's protocol time points (for rounding the shelf life down). */
    private List<BigDecimal> protocolMonths(UUID studyId) {
        List<BigDecimal> out = new ArrayList<>();
        jdbc.sql("SELECT value, unit FROM app.study_timepoint WHERE study_id = ? AND deleted_at IS NULL ORDER BY seq")
            .param(studyId)
            .query(rs -> {
                BigDecimal m = months(rs.getBigDecimal("value"), rs.getString("unit"));
                if (!out.contains(m)) {
                    out.add(m);
                }
            });
        return out;
    }

    private List<Selected> selected(List<UUID> studyIds) {
        return jdbc.sql("""
                SELECT id, site_id FROM app.study
                 WHERE id = ANY (CAST(? AS uuid[])) AND deleted_at IS NULL
                """)
            .param(studyIds.stream().map(UUID::toString).toArray(String[]::new))
            .query((rs, _) -> new Selected(rs.getObject("id", UUID.class), rs.getObject("site_id", UUID.class)))
            .list();
    }

    private String testName(UUID testMethodId) {
        return jdbc.sql("SELECT name FROM app.test_method WHERE id = ?").param(testMethodId).query(String.class)
                .optional().orElse("Test");
    }

    // ------------------------------------------------------------------ reading and signing

    /** The latest evaluations at the user's sites. */
    @AuthenticatedOnly
    @Transactional(readOnly = true)
    public List<Summary> list() {
        Scope scope = viewScope();
        return jdbc.sql("""
                SELECT e.id, e.title, e.evaluation_type, e.algorithm_id || '@' || e.algorithm_version AS algorithm,
                       e.parity_mode, e.status, p.code AS product_code, m.name AS test_name, e.condition_code,
                       COALESCE((SELECT string_agg(s.lot_number, ', ' ORDER BY s.lot_number)
                                   FROM app.evaluation_study es JOIN app.study s ON s.tenant_id = es.tenant_id
                                                                                AND s.id = es.study_id
                                  WHERE es.tenant_id = e.tenant_id AND es.evaluation_id = e.id), '') AS lots,
                       e.created_at, COALESCE(u.display_name, u.username, '') AS created_by,
                       COALESCE(sg.display_name, sg.username) AS signed_by
                  FROM app.evaluation e
                  LEFT JOIN app.product p ON p.tenant_id = e.tenant_id AND p.id = e.product_id
                  LEFT JOIN app.test_method m ON m.tenant_id = e.tenant_id AND m.id = e.test_method_id
                  LEFT JOIN app.app_user u ON u.tenant_id = e.tenant_id AND u.id = e.created_by
                  LEFT JOIN app.app_user sg ON sg.tenant_id = e.tenant_id AND sg.id = e.signed_by
                 WHERE e.deleted_at IS NULL
                """ + scope.filter().replace("s.site_id", "e.site_id") + " ORDER BY e.created_at DESC LIMIT 200")
            .params(scope.params())
            .query((rs, _) -> new Summary(rs.getObject("id", UUID.class), rs.getString("title"),
                    rs.getString("evaluation_type"), rs.getString("algorithm"), rs.getBoolean("parity_mode"),
                    rs.getString("status"), rs.getString("product_code"), rs.getString("test_name"),
                    rs.getString("condition_code"), rs.getString("lots"),
                    rs.getObject("created_at", OffsetDateTime.class), rs.getString("created_by"),
                    rs.getString("signed_by")))
            .list();
    }

    @AuthenticatedOnly
    @Transactional(readOnly = true)
    public Details get(UUID id) {
        record Row(UUID id, long version, UUID siteId, String title, String type, String algorithm, String algVersion,
                   boolean parity, String status, @Nullable String productCode, @Nullable String productName,
                   @Nullable String testName, @Nullable String condition, String input, byte[] inputHash,
                   @Nullable String output, byte @Nullable [] outputHash, @Nullable String error,
                   OffsetDateTime createdAt, @Nullable UUID createdById, String createdBy) { }
        Row r = jdbc.sql("""
                SELECT e.id, e.version, e.site_id, e.title, e.evaluation_type, e.algorithm_id, e.algorithm_version,
                       e.parity_mode, e.status, p.code AS product_code, p.name AS product_name, m.name AS test_name,
                       e.condition_code, CAST(e.input_snapshot AS text) AS input, e.input_hash,
                       CAST(e.output AS text) AS output, e.output_hash, CAST(e.error AS text) AS error, e.created_at,
                       e.created_by, COALESCE(u.display_name, u.username, '') AS created_by_name
                  FROM app.evaluation e
                  LEFT JOIN app.product p ON p.tenant_id = e.tenant_id AND p.id = e.product_id
                  LEFT JOIN app.test_method m ON m.tenant_id = e.tenant_id AND m.id = e.test_method_id
                  LEFT JOIN app.app_user u ON u.tenant_id = e.tenant_id AND u.id = e.created_by
                 WHERE e.id = ? AND e.deleted_at IS NULL
                """)
            .param(id)
            .query((rs, _) -> new Row(rs.getObject("id", UUID.class), rs.getLong("version"),
                    rs.getObject("site_id", UUID.class), rs.getString("title"), rs.getString("evaluation_type"),
                    rs.getString("algorithm_id"), rs.getString("algorithm_version"), rs.getBoolean("parity_mode"),
                    rs.getString("status"), rs.getString("product_code"), rs.getString("product_name"),
                    rs.getString("test_name"), rs.getString("condition_code"), rs.getString("input"),
                    rs.getBytes("input_hash"), rs.getString("output"), rs.getBytes("output_hash"),
                    rs.getString("error"), rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("created_by", UUID.class), rs.getString("created_by_name")))
            .optional()
            .orElseThrow(() -> ApiException.notFound("Evaluation"));
        if (!viewScope().scope().includes(r.siteId())) {
            throw ApiException.notFound("Evaluation");
        }
        List<Lot> lots = jdbc.sql("""
                SELECT s.id, s.study_code, s.lot_number FROM app.evaluation_study es
                  JOIN app.study s ON s.tenant_id = es.tenant_id AND s.id = es.study_id
                 WHERE es.evaluation_id = ? ORDER BY s.lot_number
                """)
            .param(id)
            .query((rs, _) -> new Lot(rs.getObject("id", UUID.class), rs.getString("study_code"),
                    rs.getString("lot_number")))
            .list();
        UUID me = CurrentUserHolder.require().userId();
        boolean canSign = r.status().equals("COMPLETED") && access.hasAt("evaluation.sign", r.siteId())
                && !me.equals(r.createdById());
        byte[] outHash = r.outputHash();
        return new Details(r.id(), r.version(), r.title(), r.type(), r.algorithm(), r.algVersion(), r.parity(),
                r.status(), r.productCode(), r.productName(), r.testName(), r.condition(), lots, r.input(),
                HexFormat.of().formatHex(r.inputHash()), r.output(),
                outHash == null ? null : HexFormat.of().formatHex(outHash), r.error(), r.createdAt(), r.createdBy(),
                signatures.signaturesOf(RECORD_TYPE, id), canSign);
    }

    /**
     * Signs a completed evaluation (meaning APPROVED) after re-authentication: someone with {@code evaluation.sign}
     * at the site other than who ran it. The signature binds the algorithm, the input and output hashes.
     */
    @RequirePermission("evaluation.sign")
    @Transactional
    public Details sign(UUID id, @Nullable Long expectedVersion, @Nullable String comment,
                        Supplier<ReauthEvidence> reauthentication) {
        Details d = get(id);
        UUID siteId = jdbc.sql("SELECT site_id FROM app.evaluation WHERE id = ? FOR UPDATE").param(id)
                .query(UUID.class).single();
        access.requireAt("evaluation.sign", siteId);
        if (!d.status().equals("COMPLETED")) {
            throw ApiException.invalidState(d.status(), "SIGN");
        }
        if (expectedVersion == null || expectedVersion != d.version()) {
            throw ApiException.versionConflict();
        }
        UUID me = CurrentUserHolder.require().userId();
        UUID creator = jdbc.sql("SELECT created_by FROM app.evaluation WHERE id = ?").param(id).query(UUID.class)
                .optional().orElse(null);
        if (me.equals(creator)) {
            throw ApiException.segregationOfDuties();
        }
        Map<String, @Nullable Object> content = new LinkedHashMap<>();
        content.put("evaluation", id);
        content.put("algorithm", d.algorithm() + "@" + d.algorithmVersion());
        content.put("inputHash", d.inputHash());
        content.put("outputHash", d.outputHash());
        content.put("title", d.title());
        audit.open("evaluation.sign");
        Signature signature = signatures.sign(RECORD_TYPE, id, d.version(), d.title(), siteId, content, "APPROVED",
                comment, reauthentication.get());
        jdbc.sql("""
                UPDATE app.evaluation SET status = 'SIGNED', signature_id = ?, signed_by = ?, signed_at = ?,
                       version = version + 1, updated_at = clock_timestamp(), updated_by = ?
                 WHERE id = ?
                """)
            .params(signature.id(), me, signature.signedAt().atOffset(ZoneOffset.UTC), me, id).update();
        CurrentUser user = CurrentUserHolder.require();
        audit.record(new AuditActor(me, user.displayName(), AuditActor.Type.USER),
                new AuditEventDraft("EVALUATION_SIGN", RECORD_TYPE, id, d.version(), d.title(), siteId,
                        List.of(new FieldChange("status", "COMPLETED", "SIGNED"),
                                new FieldChange("signature", null, signature.id().toString())), null, null, null));
        return get(id);
    }

    // ------------------------------------------------------------------ helpers

    private record Scope(SiteScope scope, String filter, List<Object> params) { }

    /** The sites where the user may run evaluations. */
    private Scope runScope() {
        SiteScope s = CurrentUserHolder.require().grants().scopeOf("evaluation.run");
        if (s.allSites()) {
            return new Scope(s, "", List.of());
        }
        return new Scope(s, " AND s.site_id = ANY (CAST(? AS uuid[]))",
                List.of((Object) s.siteIds().stream().map(UUID::toString).toArray(String[]::new)));
    }

    /** Evaluations are visible where the user may run, sign or view results. */
    private Scope viewScope() {
        CurrentUser me = CurrentUserHolder.require();
        SiteScope run = me.grants().scopeOf("evaluation.run");
        SiteScope sign = me.grants().scopeOf("evaluation.sign");
        SiteScope view = me.grants().scopeOf("result.view");
        if (run.allSites() || sign.allSites() || view.allSites()) {
            return new Scope(SiteScope.ALL, "", List.of());
        }
        Set<UUID> sites = new LinkedHashSet<>(run.siteIds());
        sites.addAll(sign.siteIds());
        sites.addAll(view.siteIds());
        return new Scope(SiteScope.of(sites), " AND s.site_id = ANY (CAST(? AS uuid[]))",
                List.of((Object) sites.stream().map(UUID::toString).toArray(String[]::new)));
    }

    /** A JSON tree as plain values for {@link CanonicalJson}: maps, lists, strings, booleans, BigDecimals, null. */
    static @Nullable Object plain(JsonNode node) {
        if (node.isObject()) {
            Map<String, @Nullable Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                out.put(e.getKey(), plain(e.getValue()));
            }
            return out;
        }
        if (node.isArray()) {
            List<@Nullable Object> out = new ArrayList<>();
            for (JsonNode n : node) {
                out.add(plain(n));
            }
            return out;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isNull() || node.isMissingNode()) {
            return null;
        }
        return node.asString();
    }

    static byte[] sha256(String canonical) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
