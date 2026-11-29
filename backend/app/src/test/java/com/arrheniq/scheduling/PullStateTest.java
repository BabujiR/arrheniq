package com.arrheniq.scheduling;

import com.arrheniq.testsupport.Requirement;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Requirement({"URS-SCH-004", "URS-STU-007"})
class PullStateTest {

    private static final LocalDate FROM = LocalDate.parse("2027-03-08");
    private static final LocalDate TO = LocalDate.parse("2027-03-12");

    @Test
    void aScheduledPullIsUpcomingDueOrOverdueAroundItsWindow() {
        assertEquals(PullState.UPCOMING, PullState.of("SCHEDULED", FROM, TO, FROM.minusDays(1)));
        assertEquals(PullState.DUE, PullState.of("SCHEDULED", FROM, TO, FROM), "the first day of the window counts");
        assertEquals(PullState.DUE, PullState.of("SCHEDULED", FROM, TO, TO), "the last day of the window counts");
        assertEquals(PullState.OVERDUE, PullState.of("SCHEDULED", FROM, TO, TO.plusDays(1)));
        assertEquals(PullState.DUE, PullState.of("SCHEDULED", FROM, FROM, FROM), "a window of zero days");
    }

    @Test
    void aBackEnteredPullIsNotOverdue() {
        assertEquals(PullState.BACK_ENTRY, PullState.of("SCHEDULED", FROM, TO, TO.plusDays(1), true));
        assertEquals(PullState.DUE, PullState.of("SCHEDULED", FROM, TO, TO, true), "inside its window it is due");
    }

    @Test
    void otherStatusesAreShownAsTheyAre() {
        assertEquals(PullState.CANCELLED, PullState.of("CANCELLED", FROM, TO, TO.plusDays(30)));
        assertEquals(PullState.PULLED, PullState.of("PULLED", FROM, TO, TO.plusDays(30)));
    }
}
