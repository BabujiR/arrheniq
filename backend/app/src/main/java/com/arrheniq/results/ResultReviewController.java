package com.arrheniq.results;

import com.arrheniq.kernel.security.AuthenticatedOnly;
import com.arrheniq.kernel.security.ReauthGuard;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Review and approval of results. Permissions, site scope and segregation of duties are enforced by
 * {@link ResultReviewService}; review and approval need fresh re-authentication for the time point
 * ({@code recordType=STUDY_TIMEPOINT} in the signing intent).
 */
@RestController
public class ResultReviewController {

    /** Reopening an approved result: its version and why. */
    public record Reopen(@Nullable Long expectedVersion, @Nullable String reason) { }

    private final ResultReviewService review;
    private final ReauthGuard reauth;

    ResultReviewController(ResultReviewService review, ReauthGuard reauth) {
        this.review = review;
        this.reauth = reauth;
    }

    /** Signed-in users; the service lists only what the user may review or approve at their sites. */
    @AuthenticatedOnly
    @GetMapping("/api/v1/review")
    public List<ResultReviewService.QueueItem> queue() {
        return review.queue();
    }

    /** {@code {"expectedVersion":3,"results":[{"resultId":"…","expectedVersion":4}],"comment":"…"}} */
    @PostMapping("/api/v1/study-timepoints/{id}/review")
    public ResultEntryService.TimepointResults review(@PathVariable("id") UUID id,
                                                      @RequestBody ResultReviewService.Decision body,
                                                      HttpSession session) {
        return review.review(id, body, () -> reauth.consumeForSignature(session));
    }

    @PostMapping("/api/v1/study-timepoints/{id}/approve-results")
    public ResultEntryService.TimepointResults approve(@PathVariable("id") UUID id,
                                                       @RequestBody ResultReviewService.Decision body,
                                                       HttpSession session) {
        return review.approve(id, body, () -> reauth.consumeForSignature(session));
    }

    /** {@code {"results":[{"resultId":"…","expectedVersion":4}],"reason":"…"}} */
    @AuthenticatedOnly      // result.approve.l1 or result.approve.final at the site, checked by the service
    @PostMapping("/api/v1/study-timepoints/{id}/reject-results")
    public ResultEntryService.TimepointResults reject(@PathVariable("id") UUID id,
                                                      @RequestBody ResultReviewService.Rejection body) {
        return review.reject(id, body);
    }

    @PostMapping("/api/v1/test-results/{id}/reopen")
    public ResultEntryService.TimepointResults reopen(@PathVariable("id") UUID id, @RequestBody Reopen body) {
        return review.reopen(id, body.expectedVersion(), body.reason());
    }
}
