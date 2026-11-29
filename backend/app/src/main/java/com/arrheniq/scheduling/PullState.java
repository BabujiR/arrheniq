package com.arrheniq.scheduling;

import java.time.LocalDate;

/**
 * Where a time point stands today (URS-SCH-004), from its stored status, its pull window and the site's calendar
 * date. A scheduled pull is UPCOMING before its window, DUE inside it (both ends included) and OVERDUE after it.
 * A back-entered pull (URS-STU-007) whose window has passed is BACK_ENTRY: it happened before the study was
 * entered and is recorded later, so it isn't overdue.
 */
public enum PullState {
    UPCOMING, DUE, OVERDUE, BACK_ENTRY, PULLED, IN_TESTING, COMPLETED, TERMINATED, CANCELLED;

    public static PullState of(String status, LocalDate windowFrom, LocalDate windowTo, LocalDate today) {
        return of(status, windowFrom, windowTo, today, false);
    }

    public static PullState of(String status, LocalDate windowFrom, LocalDate windowTo, LocalDate today,
                               boolean backEntered) {
        if (!status.equals("SCHEDULED")) {
            return valueOf(status);
        }
        if (today.isBefore(windowFrom)) {
            return UPCOMING;
        }
        if (!today.isAfter(windowTo)) {
            return DUE;
        }
        return backEntered ? BACK_ENTRY : OVERDUE;
    }
}
