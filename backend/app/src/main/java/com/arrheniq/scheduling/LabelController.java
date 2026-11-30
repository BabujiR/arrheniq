package com.arrheniq.scheduling;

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

/** Sample labels and their print log. Permissions are enforced by {@link LabelService}. */
@RestController
public class LabelController {

    private final LabelService labels;

    LabelController(LabelService labels) {
        this.labels = labels;
    }

    @GetMapping("/api/v1/studies/{id}/labels")
    public LabelService.LabelOptions options(@PathVariable("id") UUID id) {
        return labels.options(id);
    }

    /**
     * Prints labels and answers the file (PDF or ZPL); the print job's id is in {@code X-Label-Job}.
     * {@code {"templateCode":"STD_2D","format":"PDF_LABELS","items":[{"seq":1,"copies":3}],"reason":"…"}}
     */
    @PostMapping("/api/v1/studies/{id}/labels/print")
    public ResponseEntity<byte[]> print(@PathVariable("id") UUID id, @RequestBody LabelService.PrintRequest body) {
        LabelService.Printed printed = labels.print(id, body);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(printed.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(printed.filename()).build().toString())
                .header("X-Label-Job", printed.jobId().toString())
                .body(printed.content());
    }
}
