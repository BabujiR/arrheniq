package com.arrheniq.scheduling;

import com.arrheniq.kernel.api.ApiException;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** A study's schedule. Permissions and site scope are enforced by {@link ScheduleService}. */
@RestController
public class ScheduleController {

    /** Move a pull date: the time point's version, the new date and why. */
    public record PullDateChange(@Nullable Long expectedVersion, @Nullable LocalDate pullDate,
                                 @Nullable String reason) { }

    /** Add a time point to one study. */
    public record TimepointAdd(@Nullable Long value, @Nullable String unit, @Nullable String label,
                               @Nullable Integer unitsPlanned, @Nullable String reason) { }

    /** Cancel a time point. */
    public record Cancel(@Nullable Long expectedVersion, @Nullable String reason) { }

    private final ScheduleService schedules;

    ScheduleController(ScheduleService schedules) {
        this.schedules = schedules;
    }

    @GetMapping("/api/v1/studies/{id}/schedule")
    public StudySchedule schedule(@PathVariable("id") UUID id) {
        return schedules.schedule(id);
    }

    @PostMapping("/api/v1/studies/{id}/timepoints")
    public StudySchedule add(@PathVariable("id") UUID id, @RequestBody TimepointAdd body) {
        return schedules.addTimepoint(id, body.value(), body.unit(), body.label(), body.unitsPlanned(), body.reason());
    }

    @PutMapping("/api/v1/study-timepoints/{id}/pull-date")
    public StudySchedule changeDate(@PathVariable("id") UUID id, @RequestBody PullDateChange body) {
        return schedules.changeDate(id, version(body.expectedVersion()), body.pullDate(), body.reason());
    }

    @PostMapping("/api/v1/study-timepoints/{id}/cancel")
    public StudySchedule cancel(@PathVariable("id") UUID id, @RequestBody Cancel body) {
        return schedules.cancel(id, version(body.expectedVersion()), body.reason());
    }

    private static long version(@Nullable Long v) {
        if (v == null || v < 0) {
            throw ApiException.invalid(List.of(new ApiException.FieldError("expectedVersion", "REQUIRED",
                    "the version you loaded")));
        }
        return v;
    }
}
