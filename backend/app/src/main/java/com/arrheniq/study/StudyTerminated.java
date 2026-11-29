package com.arrheniq.study;

import java.util.UUID;

/**
 * Published when a study is terminated, inside the terminating transaction: scheduling terminates its remaining
 * scheduled time points (URS-STU-009).
 */
public record StudyTerminated(UUID studyId, String studyCode, UUID siteId, String reason) { }
