package com.arrheniq.results;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The testing work list. Permissions and site scope are enforced by {@link TestingService}. */
@RestController
public class TestingController {

    private final TestingService testing;

    TestingController(TestingService testing) {
        this.testing = testing;
    }

    @GetMapping("/api/v1/testing")
    public List<TestingService.Item> worklist() {
        return testing.worklist();
    }

    /** {@code {"startedOn":"2026-12-01","items":[{"timepointId":"…","expectedVersion":2}]}} */
    @PostMapping("/api/v1/testing/start")
    public List<TestingService.Item> start(@RequestBody TestingService.StartRequest body) {
        return testing.start(body);
    }
}
