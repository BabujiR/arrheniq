package com.arrheniq.study;

import com.arrheniq.masterdata.SpecComparison;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What approving a specification version would affect (URS-MD-005): how it differs from the effective version and
 * which studies of the specification are running. {@code studiesVisible} is false when the user can't see studies.
 * Results that would now fail come with results (S4).
 */
public record SpecImpact(UUID specVersionId, int versionNo, String status, @Nullable UUID comparedWithVersionId,
                         @Nullable Integer comparedWithVersionNo, List<SpecComparison.TestChange> changes,
                         boolean studiesVisible, List<AffectedStudy> studies) {

    /**
     * A study of this specification. {@code consequence}: LOG_IN_AGAIN for a draft or in-review study (it can't be
     * submitted or approved on a superseded version); KEEPS_ITS_VERSION for an approved study (moving it to the new
     * version is a separate step, S4).
     */
    public record AffectedStudy(UUID id, String studyCode, String lotNumber, String conditionCode, String status,
                                int specVersionNo, @Nullable LocalDate nextPullDate, String consequence) { }
}
