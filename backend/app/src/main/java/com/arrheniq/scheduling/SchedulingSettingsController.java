package com.arrheniq.scheduling;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Per-site scheduling settings. Permissions are enforced by {@link SchedulingSettingsService}. */
@RestController
public class SchedulingSettingsController {

    private final SchedulingSettingsService service;

    SchedulingSettingsController(SchedulingSettingsService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/scheduling-settings")
    public List<SiteScheduling> list() {
        return service.list();
    }

    @PutMapping("/api/v1/scheduling-settings/{siteId}")
    public SiteScheduling update(@PathVariable("siteId") UUID siteId,
                                 @RequestBody SchedulingSettingsService.Input body) {
        return service.update(siteId, body);
    }
}
