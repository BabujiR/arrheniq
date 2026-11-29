package com.arrheniq.results;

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

import java.util.UUID;

/** Results import. Permissions and site scope are enforced by {@link ResultImportService}. */
@RestController
public class ResultImportController {

    public record TemplateRequest(@Nullable String format, @Nullable UUID studyId) { }

    public record Change(@Nullable Long expectedVersion) { }

    private final ResultImportService imports;

    ResultImportController(ResultImportService imports) {
        this.imports = imports;
    }

    /** {@code {"format":"xlsx","studyId":null}} */
    @PostMapping("/api/v1/results/import-template")
    public ResponseEntity<byte[]> template(@RequestBody TemplateRequest body) {
        ResultImportService.Template t = imports.template(body.format(), body.studyId());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(t.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(t.filename()).build().toString())
                .body(t.content());
    }

    /** {@code {"fileName":"results.xlsx","content":"<base64>"}}: validated into a preview. */
    @PostMapping("/api/v1/results/imports")
    public ResultImportService.Job upload(@RequestBody ResultImportService.Upload body) {
        return imports.upload(body);
    }

    @GetMapping("/api/v1/results/imports/{id}")
    public ResultImportService.Job get(@PathVariable("id") UUID id) {
        return imports.get(id);
    }

    @PostMapping("/api/v1/results/imports/{id}/apply")
    public ResultImportService.Job apply(@PathVariable("id") UUID id, @RequestBody Change body) {
        return imports.apply(id, body.expectedVersion());
    }

    @PostMapping("/api/v1/results/imports/{id}/cancel")
    public ResultImportService.Job cancel(@PathVariable("id") UUID id, @RequestBody Change body) {
        return imports.cancel(id, body.expectedVersion());
    }
}
