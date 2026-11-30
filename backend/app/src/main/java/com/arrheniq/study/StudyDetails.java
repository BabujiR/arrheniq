package com.arrheniq.study;

import com.arrheniq.kernel.esign.ApprovalService;
import com.arrheniq.kernel.esign.Signature;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** One study with everything the study page shows except its schedule (scheduling module). */
public record StudyDetails(StudySummary study, long version, @Nullable LocalDate manufactureDate,
                           @Nullable LocalDate expiryDate, String reasonCode, String reasonLabel,
                           String studyLengthCode, String studyLengthLabel, String storageLocationCode,
                           String storageLocationLabel, @Nullable String proprietaryStudyId, @Nullable String notes,
                           int unitsPlaced, int reserveUnits, @Nullable String fillUnitCode,
                           @Nullable String scheduleAlgorithm, @Nullable Instant approvedAt, List<Sibling> siblings,
                           List<Signature> signatures, ApprovalService.Progress approval, Instant createdAt,
                           @Nullable Instant updatedAt, BackEntry backEntry, @Nullable Termination termination,
                           @Nullable Completion completion) {

    /**
     * Back-entry (URS-STU-007): whether it is attested, why, by whom and when; for a study not yet approved also
     * the pull dates that are already past (non-empty means it needs the attestation).
     */
    public record BackEntry(boolean attested, @Nullable String reason, @Nullable String attestedBy,
                            @Nullable Instant attestedAt, List<String> pastPullDates) { }

    /** When the last time point settled and who settled it (S5.6). */
    public record Completion(Instant at, @Nullable String by) { }

    /** Why and when the study was terminated (URS-STU-009). */
    public record Termination(String reason, Instant at) { }

    /** Another study of the same login (same lot, other condition). */
    public record Sibling(UUID id, String studyCode, String conditionCode, String conditionLabel, String status) { }
}
