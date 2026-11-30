package com.arrheniq.scheduling;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** A study's inventory. Permissions and site scope are enforced by {@link InventoryService}. */
@RestController
public class InventoryController {

    private final InventoryService inventory;

    InventoryController(InventoryService inventory) {
        this.inventory = inventory;
    }

    @GetMapping("/api/v1/studies/{id}/inventory")
    public StudyInventory inventory(@PathVariable("id") UUID id) {
        return inventory.inventory(id);
    }
}
