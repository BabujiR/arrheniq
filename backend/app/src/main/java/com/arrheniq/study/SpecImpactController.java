package com.arrheniq.study;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Impact preview of a specification version. Permissions are enforced by {@link SpecImpactService}. */
@RestController
public class SpecImpactController {

    private final SpecImpactService service;

    SpecImpactController(SpecImpactService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/spec-versions/{id}/impact")
    public SpecImpact impact(@PathVariable("id") UUID id) {
        return service.impact(id);
    }
}
