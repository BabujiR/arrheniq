package com.arrheniq.evaluation;

import com.arrheniq.kernel.security.AuthenticatedOnly;
import com.arrheniq.kernel.security.ReauthGuard;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Statistical evaluations. Permissions and site scope are enforced by {@link EvaluationService}; signing needs
 * fresh re-authentication for the evaluation ({@code recordType=EVALUATION} in the signing intent).
 */
@RestController
public class EvaluationController {

    public record Sign(@Nullable Long expectedVersion, @Nullable String comment) { }

    private final EvaluationService evaluations;
    private final ReauthGuard reauth;

    EvaluationController(EvaluationService evaluations, ReauthGuard reauth) {
        this.evaluations = evaluations;
        this.reauth = reauth;
    }

    @GetMapping("/api/v1/evaluations/engine")
    public EvaluationService.EngineStatus engine() {
        return evaluations.engine();
    }

    @GetMapping("/api/v1/evaluations/choices")
    public List<EvaluationService.Choice> choices() {
        return evaluations.choices();
    }

    @GetMapping("/api/v1/evaluations/data")
    public List<EvaluationService.StudyData> data(@RequestParam("productId") UUID productId,
                                                  @RequestParam("testMethodId") UUID testMethodId,
                                                  @RequestParam("conditionCode") String conditionCode) {
        return evaluations.data(productId, testMethodId, conditionCode);
    }

    @PostMapping("/api/v1/evaluations")
    public EvaluationService.Details run(@RequestBody EvaluationService.Run body) {
        return evaluations.run(body);
    }

    @AuthenticatedOnly      // the service lists only the user's sites
    @GetMapping("/api/v1/evaluations")
    public List<EvaluationService.Summary> list() {
        return evaluations.list();
    }

    @AuthenticatedOnly      // the service shows only evaluations of the user's sites
    @GetMapping("/api/v1/evaluations/{id}")
    public EvaluationService.Details get(@PathVariable("id") UUID id) {
        return evaluations.get(id);
    }

    @PostMapping("/api/v1/evaluations/{id}/sign")
    public EvaluationService.Details sign(@PathVariable("id") UUID id, @RequestBody Sign body, HttpSession session) {
        return evaluations.sign(id, body.expectedVersion(), body.comment(), () -> reauth.consumeForSignature(session));
    }
}
