package com.arrheniq.results;

import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Results entry and flagged results. Permissions and site scope are enforced by {@link ResultEntryService} and
 * {@link FlaggedResultsService}.
 */
@RestController
public class ResultEntryController {

    /** A status change: the result's version, and for "not tested" the reason. */
    public record Change(@Nullable Long expectedVersion, @Nullable String reason) { }

    /** The investigation a result is linked to, and why when the link changes. */
    public record Investigation(@Nullable Long expectedVersion, @Nullable String reference,
                                @Nullable String reason) { }

    private final ResultEntryService results;
    private final FlaggedResultsService flagged;

    ResultEntryController(ResultEntryService results, FlaggedResultsService flagged) {
        this.results = results;
        this.flagged = flagged;
    }

    /** OOS, alert and OOT results; {@code flag}: OOS, ALERT or OOT (all when absent). */
    @GetMapping("/api/v1/results/flagged")
    public List<FlaggedResultsService.Item> flagged(@RequestParam(name = "flag", required = false)
                                                    @Nullable String flag) {
        return flagged.list(flag);
    }

    @GetMapping("/api/v1/study-timepoints/{id}/results")
    public ResultEntryService.TimepointResults timepoint(@PathVariable("id") UUID id) {
        return results.timepoint(id);
    }

    /** {@code {"expectedVersion":0,"replicates":["98.7","99.1","<LOQ"],"testDate":"2026-12-01","reference":"NB-12/34"}} */
    @PutMapping("/api/v1/test-results/{id}")
    public ResultEntryService.TimepointResults save(@PathVariable("id") UUID id,
                                                    @RequestBody ResultEntryService.Draft body) {
        return results.save(id, body);
    }

    @PostMapping("/api/v1/test-results/{id}/submit")
    public ResultEntryService.TimepointResults submit(@PathVariable("id") UUID id, @RequestBody Change body) {
        return results.submit(id, body.expectedVersion());
    }

    @PostMapping("/api/v1/test-results/{id}/not-tested")
    public ResultEntryService.TimepointResults notTested(@PathVariable("id") UUID id, @RequestBody Change body) {
        return results.notTested(id, body.expectedVersion(), body.reason());
    }

    /** {@code {"expectedVersion":3,"reference":"DEV-2026-0142"}} */
    @PostMapping("/api/v1/test-results/{id}/investigation")
    public ResultEntryService.TimepointResults investigation(@PathVariable("id") UUID id,
                                                             @RequestBody Investigation body) {
        return results.linkInvestigation(id, body.expectedVersion(), body.reference(), body.reason());
    }
}
