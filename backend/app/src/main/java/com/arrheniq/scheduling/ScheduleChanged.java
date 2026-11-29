package com.arrheniq.scheduling;

import java.util.UUID;

/**
 * Published inside the transaction when a study's time points were created or added (approval, a time point
 * added to the study). Results plan the tests of the new time points in the same transaction (URS-RES-001).
 */
public record ScheduleChanged(UUID studyId) { }
