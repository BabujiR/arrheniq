package com.arrheniq.scheduling;

import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Extra pulls and reversals. Permissions and site scope are enforced by {@link InventoryActionService}. */
@RestController
public class InventoryActionController {

    /** Why an entry is reversed. */
    public record Reversal(@Nullable String reason) { }

    private final InventoryActionService actions;

    InventoryActionController(InventoryActionService actions) {
        this.actions = actions;
    }

    /** {@code {"units":2,"pulledOn":"2026-12-01","comment":"Retest of assay"}} */
    @PostMapping("/api/v1/study-timepoints/{id}/extra-pull")
    public StudyInventory extraPull(@PathVariable("id") UUID id, @RequestBody InventoryActionService.ExtraPull body) {
        return actions.extraPull(id, body);
    }

    /** {@code {"reason":"Wrong study pulled"}} */
    @PostMapping("/api/v1/inventory-entries/{id}/reverse")
    public StudyInventory reverse(@PathVariable("id") UUID id, @RequestBody Reversal body) {
        return actions.reverse(id, body.reason());
    }
}
