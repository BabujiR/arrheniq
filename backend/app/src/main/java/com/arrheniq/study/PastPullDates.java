package com.arrheniq.study;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Which pull dates of a study would already be in the past (implemented by scheduling, which owns the date
 * engine). A study with such dates is a back-entry and needs an attestation before it can be submitted
 * (URS-STU-007).
 */
public interface PastPullDates {

    /** Time points after the initial one whose pull date is before today at the site, e.g. "3M (2026-03-02)". */
    List<String> past(UUID protocolVersionId, UUID siteId, LocalDate onStabilityDate);
}
