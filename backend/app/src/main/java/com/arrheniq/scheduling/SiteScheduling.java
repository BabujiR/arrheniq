package com.arrheniq.scheduling;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A site's scheduling settings as the settings screen shows them (URS-SCH-002, URS-TEN-003): the effective
 * weekend and holiday rules, the pull window and the holiday calendar. {@code siteOverrides} lists the settings
 * the site sets itself; the others are the tenant defaults. {@code version} is the site's (optimistic locking).
 */
public record SiteScheduling(UUID siteId, String siteCode, String siteName, String timeZone, long version,
                             DateRule saturdayRule, DateRule sundayRule, DateRule holidayRule, int pullWindowDays,
                             List<LocalDate> holidays, List<String> siteOverrides) { }
