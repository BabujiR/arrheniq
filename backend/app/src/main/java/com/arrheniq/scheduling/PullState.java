package com.arrheniq.scheduling;

import java.time.LocalDate;

/**
 * Where a time point stands today (URS-SCH-004), from its stored status, its pull window and the site's calendar
 * date. A scheduled pull is UPCOMING before its window, DUE inside it (both ends included) and OVERDUE after it.
 */
public enum PullState {
    UPCOMING, DUE, OVERDUE, PULLED, IN_TESTING, COMPLETED, TERMINATED, CANCELLED;

    public static PullState of(String status, LocalDate windowFrom, LocalDate windowTo, LocalDate today) {
        if (!status.equals("SCHEDULED")) {
            return valueOf(status);
        }
        if (today.isBefore(windowFrom)) {
            return UPCOMING;
        }
        return today.isAfter(windowTo) ? OVERDUE : DUE;
    }
}
