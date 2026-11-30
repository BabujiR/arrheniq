package com.arrheniq.scheduling;

import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

/** Pull work list and calendar. Permissions are enforced by {@link PullCalendarService}. */
@RestController
public class PullCalendarController {

    private final PullCalendarService service;

    PullCalendarController(PullCalendarService service) {
        this.service = service;
    }

    /** {@code GET /api/v1/pulls?from=2026-11-30&to=2026-12-06[&siteId=…][&storageLocation=CH-01]} */
    @GetMapping("/api/v1/pulls")
    public PullCalendar pulls(@RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                              @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                              @RequestParam(name = "siteId", required = false) @Nullable UUID siteId,
                              @RequestParam(name = "storageLocation", required = false)
                              @Nullable String storageLocation) {
        return service.pulls(from, to, siteId, storageLocation);
    }
}
