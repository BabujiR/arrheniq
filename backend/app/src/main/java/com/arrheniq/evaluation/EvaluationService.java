package com.arrheniq.evaluation;

import com.arrheniq.kernel.api.ApiException;
import com.arrheniq.kernel.security.RequirePermission;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Statistical evaluations (URS-EVA-*). S5.1: the statistics engine's status and algorithms, so a statistician (or
 * an administrator checking an installation) can see that the engine is reachable and which validated algorithm
 * versions it offers. Running and signing evaluations follow in S5.5.
 */
@Service
public class EvaluationService {

    /** The engine's status: reachable, and its algorithms; or why not. */
    public record EngineStatus(boolean available, List<StatsClient.Algorithm> algorithms, String message) { }

    private final StatsClient stats;

    EvaluationService(StatsClient stats) {
        this.stats = stats;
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
}
