package com.arrheniq.evaluation;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Evaluations. Permissions are enforced by {@link EvaluationService}. */
@RestController
public class EvaluationController {

    private final EvaluationService evaluations;

    EvaluationController(EvaluationService evaluations) {
        this.evaluations = evaluations;
    }

    @GetMapping("/api/v1/evaluations/engine")
    public EvaluationService.EngineStatus engine() {
        return evaluations.engine();
    }
}
