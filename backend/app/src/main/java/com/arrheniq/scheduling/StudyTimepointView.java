package com.arrheniq.scheduling;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One time point of a study's schedule (URS-SCH-001/002/003/004/007): when it is due, why the date moved (a rule,
 * or {@code MANUAL} with {@code statusReason}), the pull window (± {@code scheduling.pull_window_days}), its stored
 * status and where it stands today ({@link PullState}). {@code fromProtocol} is false for time points added to this
 * study only; {@code backEntered} marks a pull that was already past when the study was entered (URS-STU-007).
 * Once pulled: the date pulled (site calendar date), by whom, and EARLY or LATE when outside the window (S3.2).
 */
public record StudyTimepointView(UUID id, long version, int seq, String label, long value, String unit,
                                 LocalDate calculatedDate, LocalDate pullDate, @Nullable String ruleApplied,
                                 LocalDate windowFrom, LocalDate windowTo, int unitsPlanned, String status,
                                 PullState state, @Nullable String statusReason, boolean fromProtocol,
                                 boolean backEntered, @Nullable LocalDate pulledOn, @Nullable String pulledBy,
                                 @Nullable String pulledOutOfWindow) { }
