package com.arrheniq.scheduling;

import com.arrheniq.kernel.security.ReauthGuard;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Destruction of units and its witness signature. Permissions are enforced by {@link DestructionService}. */
@RestController
public class DestructionController {

    private final DestructionService destruction;
    private final ReauthGuard reauth;

    DestructionController(DestructionService destruction, ReauthGuard reauth) {
        this.destruction = destruction;
        this.reauth = reauth;
    }

    @GetMapping("/api/v1/studies/{id}/destruction-witnesses")
    public List<DestructionService.Witness> witnesses(@PathVariable("id") UUID id) {
        return destruction.witnesses(id);
    }

    /**
     * Records a destruction signed by the current user (re-authenticated for STUDY {id} at expectedVersion):
     * {@code {"expectedVersion":3,"units":4,"destroyedOn":"2026-12-01","method":"Incineration",
     * "witnessUserId":"…","comment":"…"}}.
     */
    @PostMapping("/api/v1/studies/{id}/destroy")
    public StudyInventory destroy(@PathVariable("id") UUID id, @RequestBody DestructionService.Input body,
                                  HttpSession session) {
        return destruction.destroy(id, body, () -> reauth.consumeForSignature(session));
    }

    /** The witness signs (re-authenticated for INVENTORY_ENTRY {id} at version 0). */
    @PostMapping("/api/v1/inventory-entries/{id}/witness")
    public StudyInventory witness(@PathVariable("id") UUID id, HttpSession session) {
        return destruction.witness(id, () -> reauth.consumeForSignature(session));
    }

    @GetMapping("/api/v1/destructions/awaiting-my-witness")
    public List<DestructionService.AwaitingWitness> awaitingMyWitness() {
        return destruction.awaitingMyWitness();
    }
}
