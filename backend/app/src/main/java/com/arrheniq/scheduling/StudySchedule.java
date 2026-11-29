package com.arrheniq.scheduling;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** A study's stored schedule (empty until the study is approved) and today's date at the study's site. */
public record StudySchedule(UUID studyId, @Nullable String algorithm, LocalDate today,
                            List<StudyTimepointView> timepoints) { }
