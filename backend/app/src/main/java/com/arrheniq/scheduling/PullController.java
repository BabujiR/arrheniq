package com.arrheniq.scheduling;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Recording pulls. Permissions and site scope are enforced by {@link PullService}. */
@RestController
public class PullController {

    private final PullService pulls;

    PullController(PullService pulls) {
        this.pulls = pulls;
    }

    /**
     * {@code POST /api/v1/pulls/record}
     * {@code {"pulledOn":"2026-11-30","items":[{"timepointId":"…","expectedVersion":0,"units":3,
     * "scannedLabel":"260001-01"}],"comment":"…"}}: all pulls or none.
     */
    @PostMapping("/api/v1/pulls/record")
    public List<PullService.Recorded> record(@RequestBody PullService.Request request) {
        return pulls.record(request);
    }
}
