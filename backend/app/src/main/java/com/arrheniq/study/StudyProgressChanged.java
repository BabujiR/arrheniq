package com.arrheniq.study;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * Published inside the transaction that settles or reopens a study's time point (a time point completed or
 * cancelled, an approved result reopened): the study completes when nothing is left to pull or test, and goes back
 * to APPROVED when work is reopened ({@link StudyCompletion}).
 *
 * @param reason why the work was reopened (kept with the study's audit event); none when it settled
 */
public record StudyProgressChanged(UUID studyId, @Nullable String reason) { }
