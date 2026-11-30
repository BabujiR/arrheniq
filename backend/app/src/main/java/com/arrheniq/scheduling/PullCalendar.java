package com.arrheniq.scheduling;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The pull work list and calendar (URS-SCH-005): scheduled pulls of approved studies in a date range, plus every
 * overdue pull whatever its date, and the site holidays in the range. {@code today} is per site (ADR 0012).
 */
public record PullCalendar(LocalDate from, LocalDate to, List<Pull> pulls, List<Holiday> holidays) {

    public record Pull(UUID timepointId, long version, UUID studyId, String studyCode, UUID siteId, String siteCode,
                       String productCode, String productName, String lotNumber, String conditionLabel,
                       String storageLocationCode, String storageLocationLabel, String label, LocalDate pullDate,
                       LocalDate windowFrom, LocalDate windowTo, int unitsPlanned, PullState state,
                       @Nullable String ruleApplied, LocalDate siteToday) { }

    public record Holiday(UUID siteId, String siteCode, LocalDate date) { }
}
