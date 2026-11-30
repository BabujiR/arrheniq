package com.arrheniq.reporting;

import com.arrheniq.kernel.security.AuthenticatedOnly;
import com.arrheniq.kernel.security.ReauthGuard;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Generated reports (URS-RPT-*). Permissions and site scope are enforced by {@link ReportService}; signing needs
 * fresh re-authentication for the report ({@code recordType=GENERATED_REPORT} in the signing intent).
 */
@RestController
public class ReportController {

    public record Sign(@Nullable Long expectedVersion, @Nullable String comment) { }

    private final ReportService reports;
    private final ReauthGuard reauth;

    ReportController(ReportService reports, ReauthGuard reauth) {
        this.reports = reports;
        this.reauth = reauth;
    }

    @AuthenticatedOnly
    @GetMapping("/api/v1/reports/codes")
    public List<String> codes() {
        return reports.codes();
    }

    /** {@code {"reportCode":"SPECIFICATION","parameters":{"specVersionId":"…"}}} */
    @PostMapping("/api/v1/reports")
    public ReportService.Report generate(@RequestBody ReportService.Generate body) {
        return reports.generate(body);
    }

    @AuthenticatedOnly      // the service shows only reports of the user's sites
    @GetMapping("/api/v1/reports")
    public List<ReportService.Report> list() {
        return reports.list();
    }

    @AuthenticatedOnly      // the service shows only reports of the user's sites
    @GetMapping("/api/v1/reports/{id}")
    public ReportService.Report get(@PathVariable("id") UUID id) {
        return reports.get(id);
    }

    /** The stored PDF; its SHA-256 (checked before it is sent) is in {@code X-Content-SHA256}. */
    @AuthenticatedOnly      // the service shows only reports of the user's sites
    @GetMapping("/api/v1/reports/{id}/file")
    public ResponseEntity<byte[]> file(@PathVariable("id") UUID id) {
        ReportService.File f = reports.download(id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(f.filename()).build().toString())
                .header("X-Content-SHA256", f.sha256())
                .body(f.content());
    }

    @PostMapping("/api/v1/reports/{id}/sign")
    public ReportService.Report sign(@PathVariable("id") UUID id, @RequestBody Sign body, HttpSession session) {
        return reports.sign(id, body.expectedVersion(), body.comment(), () -> reauth.consumeForSignature(session));
    }
}
