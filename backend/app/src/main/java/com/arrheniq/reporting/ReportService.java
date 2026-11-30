package com.arrheniq.reporting;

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
import tools.jackson.databind.node.JsonNodeFactory;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Generated reports (URS-RPT-001/002/005, ADR 0020). A report is generated from the same service as the screen,
 * rendered to PDF/A with the common header and footer, stored write-once under a new document number with its
 * SHA-256, and recorded (COMPLETED). Every download is checked against the hash and audited (EXPORT). A report can
 * be signed (meaning APPROVED) by someone with {@code report.sign} at its site, after re-authentication.
 */
@Service
public class ReportService {

    static final String RECORD_TYPE = "GENERATED_REPORT";
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.US);
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm z", Locale.US);
    private static final List<String> VIEW = List.of("report.generate", "report.sign");

    /** What to generate: a report code and its parameters, e.g. {@code {"specVersionId":"…"}}. */
    public record Generate(@Nullable String reportCode, @Nullable JsonNode parameters) { }

    /** A report as listed and shown. */
    public record Report(UUID id, long version, String documentNumber, String reportCode, String reportVersion,
                         String title, String format, String status, @Nullable String siteCode, long sizeBytes,
                         String sha256, OffsetDateTime generatedAt, String generatedBy,
                         @JsonRawValue String parameters, List<Signature> signatures, boolean canSign) { }

    /** The stored file, checked against its hash. */
    public record File(String filename, String contentType, byte[] content, String sha256) { }

    private record Row(UUID id, long version, @Nullable UUID siteId, @Nullable String siteCode, String documentNumber,
                       String reportCode, String reportVersion, String title, String format, String status,
                       String objectKey, byte[] sha256, long size, OffsetDateTime generatedAt,
                       @Nullable UUID createdBy, String generatedBy, String parameters) { }

    private final JdbcClient jdbc;
    private final Map<String, ReportDefinition> definitions;
    private final PdfRenderer renderer;
    private final DocumentStore store;
    private final AuditService audit;
    private final SignatureService signatures;
    private final Access access;
    private final Clock clock;

    ReportService(JdbcClient jdbc, List<ReportDefinition> definitions, PdfRenderer renderer, DocumentStore store,
                  AuditService audit, SignatureService signatures, Access access, Clock clock) {
        this.jdbc = jdbc;
        this.definitions = definitions.stream()
                .collect(Collectors.toUnmodifiableMap(ReportDefinition::code, Function.identity()));
        this.renderer = renderer;
        this.store = store;
        this.audit = audit;
        this.signatures = signatures;
        this.access = access;
        this.clock = clock;
    }

    /** The report codes that can be generated. */
    @AuthenticatedOnly
    public List<String> codes() {
        return definitions.keySet().stream().sorted().toList();
    }

    /** Generates, stores and records a report (COMPLETED). */
    @RequirePermission("report.generate")
    @Transactional
    public Report generate(Generate in) {
        ReportDefinition def = in.reportCode() == null ? null : definitions.get(in.reportCode());
        if (def == null) {
            throw ApiException.invalid(List.of(new FieldError("reportCode", in.reportCode() == null ? "REQUIRED"
                    : "UNKNOWN", "one of " + codes())));
        }
        JsonNode parameters = in.parameters() == null ? JsonNodeFactory.instance.objectNode() : in.parameters();
        ReportDefinition.Prepared prepared = def.prepare(parameters);
        UUID siteId = prepared.siteId();
        access.requireAt("report.generate", siteId);

        CurrentUser me = CurrentUserHolder.require();
        Site site = site(siteId);
        Instant now = clock.instant();
        UUID id = UUID.randomUUID();
        String number = nextDocumentNumber(now.atZone(site.zone()).getYear());
        ReportHeader header = new ReportHeader(company(), site.name(), prepared.title(), prepared.subtitle(), number,
                def.code(), def.templateVersion(), me.displayName(), UTC.format(now.atOffset(ZoneOffset.UTC)),
                LOCAL.format(now.atZone(site.zone())), prepared.watermark());
        byte[] pdf = renderer.pdf(def.template(), header, def.model(prepared, site.zone()));
        byte[] sha = sha256(pdf);
        String key = "reports/" + me.tenantId() + "/" + id + ".pdf";
        store.put(key, pdf, "application/pdf", sha);

        String params = CanonicalJson.write(prepared.parameters());
        audit.open("report.generate");
        jdbc.sql("""
                INSERT INTO app.generated_report (tenant_id, id, created_by, site_id, report_code, report_version,
                                                  document_number, title, format, parameters, object_key, sha256,
                                                  size_bytes, status, generated_at)
                VALUES (app.current_tenant(), ?, ?, ?, ?, ?, ?, ?, 'PDF', CAST(? AS jsonb), ?, ?, ?, 'COMPLETED', ?)
                """)
            .params(Arrays.asList(id, me.userId(), siteId, def.code(), def.templateVersion(), number,
                    prepared.title(), params, key, sha, (long) pdf.length, now.atOffset(ZoneOffset.UTC)))
            .update();
        audit.record(actor(me), new AuditEventDraft("REPORT_GENERATE", RECORD_TYPE, id, 0L, number, siteId,
                List.of(new FieldChange("report", null, def.code() + "@" + def.templateVersion()),
                        new FieldChange("parameters", null, params),
                        new FieldChange("sha256", null, HexFormat.of().formatHex(sha))), null, null, null));
        return get(id);
    }

    /** Reports of the user's sites, newest first. */
    @AuthenticatedOnly
    @Transactional(readOnly = true)
    public List<Report> list() {
        SiteScope scope = viewScope();
        List<Report> out = new ArrayList<>();
        for (Row r : rows("ORDER BY g.generated_at DESC LIMIT 500", List.of())) {
            if (visible(scope, r)) {
                out.add(report(r, List.of()));
            }
        }
        return out;
    }

    @AuthenticatedOnly
    @Transactional(readOnly = true)
    public Report get(UUID id) {
        Row r = row(id);
        return report(r, signatures.signaturesOf(RECORD_TYPE, id));
    }

    /** The stored PDF, checked against its SHA-256 (ARQ-RPT-002), with the download in the audit trail. */
    @AuthenticatedOnly
    @Transactional
    public File download(UUID id) {
        Row r = row(id);
        byte[] content = store.get(r.objectKey());
        byte[] sha = sha256(content);
        if (!MessageDigest.isEqual(sha, r.sha256())) {
            throw new ApiException(500, "ARQ-RPT-002", "The stored document " + r.documentNumber()
                    + " doesn't match its recorded hash; it was not delivered. Contact your administrator.",
                    List.of());
        }
        audit.open("report.download");
        audit.record(actor(CurrentUserHolder.require()), new AuditEventDraft("EXPORT", RECORD_TYPE, id, r.version(),
                r.documentNumber(), r.siteId(), List.of(new FieldChange("downloaded", null,
                        HexFormat.of().formatHex(sha))), null, null, null));
        return new File(r.documentNumber() + ".pdf", "application/pdf", content, HexFormat.of().formatHex(sha));
    }

    /** Signs a COMPLETED report (meaning APPROVED) over its number, report, template version and SHA-256. */
    @RequirePermission("report.sign")
    @Transactional
    public Report sign(UUID id, @Nullable Long expectedVersion, @Nullable String comment,
                       Supplier<ReauthEvidence> reauthentication) {
        Row r = row(id);
        jdbc.sql("SELECT id FROM app.generated_report WHERE id = ? FOR UPDATE").param(id).query(UUID.class).single();
        access.requireAt("report.sign", r.siteId());
        if (!r.status().equals("COMPLETED")) {
            throw ApiException.invalidState(r.status(), "SIGN");
        }
        if (expectedVersion == null || expectedVersion != r.version()) {
            throw ApiException.versionConflict();
        }
        Map<String, @Nullable Object> content = new LinkedHashMap<>();
        content.put("documentNumber", r.documentNumber());
        content.put("report", r.reportCode() + "@" + r.reportVersion());
        content.put("sha256", HexFormat.of().formatHex(r.sha256()));
        content.put("title", r.title());
        audit.open("report.sign");
        Signature signature = signatures.sign(RECORD_TYPE, id, r.version(), r.documentNumber(), r.siteId(), content,
                "APPROVED", comment, reauthentication.get());
        CurrentUser me = CurrentUserHolder.require();
        jdbc.sql("""
                UPDATE app.generated_report SET status = 'SIGNED', signature_id = ?, signed_by = ?, signed_at = ?,
                       version = version + 1
                 WHERE id = ?
                """)
            .params(signature.id(), me.userId(), signature.signedAt().atOffset(ZoneOffset.UTC), id).update();
        audit.record(actor(me), new AuditEventDraft("REPORT_SIGN", RECORD_TYPE, id, r.version(), r.documentNumber(),
                r.siteId(), List.of(new FieldChange("status", "COMPLETED", "SIGNED"),
                        new FieldChange("signature", null, signature.id().toString())), null, null, null));
        return get(id);
    }

    // ------------------------------------------------------------------ helpers

    private Report report(Row r, List<Signature> sigs) {
        boolean canSign = r.status().equals("COMPLETED") && access.hasAt("report.sign", r.siteId());
        return new Report(r.id(), r.version(), r.documentNumber(), r.reportCode(), r.reportVersion(), r.title(),
                r.format(), r.status(), r.siteCode(), r.size(), HexFormat.of().formatHex(r.sha256()), r.generatedAt(),
                r.generatedBy(), r.parameters(), sigs, canSign);
    }

    private Row row(UUID id) {
        Row r = rows("AND g.id = ?", List.of(id)).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Report"));
        if (!visible(viewScope(), r)) {
            throw ApiException.notFound("Report");
        }
        return r;
    }

    private List<Row> rows(String tail, List<?> params) {
        return jdbc.sql("""
                SELECT g.id, g.version, g.site_id, s.code AS site_code, g.document_number, g.report_code,
                       g.report_version, g.title, g.format, g.status, g.object_key, g.sha256, g.size_bytes,
                       g.generated_at, g.created_by, COALESCE(u.display_name, '') AS generated_by,
                       g.parameters::text AS parameters
                  FROM app.generated_report g
                  LEFT JOIN app.site s ON s.tenant_id = g.tenant_id AND s.id = g.site_id
                  LEFT JOIN app.app_user u ON u.tenant_id = g.tenant_id AND u.id = g.created_by
                 WHERE g.deleted_at IS NULL AND g.status IN ('COMPLETED', 'SIGNED')
                """ + tail)
            .params(params)
            .query((rs, _) -> new Row(rs.getObject("id", UUID.class), rs.getLong("version"),
                    rs.getObject("site_id", UUID.class), rs.getString("site_code"), rs.getString("document_number"),
                    rs.getString("report_code"), rs.getString("report_version"), rs.getString("title"),
                    rs.getString("format"), rs.getString("status"), rs.getString("object_key"),
                    rs.getBytes("sha256"), rs.getLong("size_bytes"), rs.getObject("generated_at", OffsetDateTime.class),
                    rs.getObject("created_by", UUID.class), rs.getString("generated_by"), rs.getString("parameters")))
            .list();
    }

    /** Reports are visible where the user may generate or sign them. */
    private static SiteScope viewScope() {
        CurrentUser me = CurrentUserHolder.require();
        SiteScope scope = SiteScope.NONE;
        for (String p : VIEW) {
            scope = scope.union(me.grants().scopeOf(p));
        }
        return scope;
    }

    private static boolean visible(SiteScope scope, Row r) {
        return r.siteId() == null ? !scope.isEmpty() : scope.includes(r.siteId());
    }

    private record Site(String name, ZoneId zone) { }

    private Site site(@Nullable UUID siteId) {
        if (siteId == null) {
            return new Site("All sites", ZoneId.of("UTC"));
        }
        return jdbc.sql("SELECT code || ' · ' || name AS name, time_zone FROM app.site WHERE id = ?")
                .param(siteId)
                .query((rs, _) -> new Site(rs.getString("name"), ZoneId.of(rs.getString("time_zone"))))
                .single();
    }

    private String company() {
        return jdbc.sql("""
                SELECT value #>> '{}' FROM app.tenant_setting
                 WHERE setting_key = 'company.name' AND site_id IS NULL AND deleted_at IS NULL
                """).query(String.class).optional().orElse("");
    }

    /** RPT-&lt;year&gt;-&lt;nnnnnn&gt;, per tenant and year, never reused (row-locked counter). */
    private String nextDocumentNumber(int year) {
        long n = jdbc.sql("""
                INSERT INTO app.tenant_sequence (tenant_id, name, scope_key, next_value)
                VALUES (app.current_tenant(), 'REPORT_DOCUMENT', ?, 2)
                ON CONFLICT (tenant_id, name, scope_key)
                DO UPDATE SET next_value = app.tenant_sequence.next_value + 1
                RETURNING next_value - 1
                """)
            .param(String.valueOf(year)).query(Long.class).single();
        return String.format(Locale.ROOT, "RPT-%d-%06d", year, n);
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static AuditActor actor(CurrentUser me) {
        return new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER);
    }
}
