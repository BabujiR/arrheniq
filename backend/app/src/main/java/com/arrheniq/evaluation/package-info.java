/**
 * Evaluation: statistical evaluations of approved results (shelf-life regression, poolability, summary statistics;
 * URS-EVA-*), run by the stateless statistics engine arrheniq-stats (ADR 0002) with versioned algorithms and
 * immutable input snapshots (ADR 0011).
 */
@org.jspecify.annotations.NullMarked
@org.springframework.modulith.ApplicationModule(displayName = "Evaluation")
package com.arrheniq.evaluation;
