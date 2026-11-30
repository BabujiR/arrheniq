package com.arrheniq.study;

import java.util.UUID;

/**
 * Whether labels were printed for a study (implemented by scheduling, which owns labels). With the tenant setting
 * {@code labels.required_for_study_approval} a study can't be approved before its labels are printed (URS-LBL-004,
 * eSTAR BR-014).
 */
public interface LabelsPrinted {

    boolean anyPrinted(UUID studyId);
}
