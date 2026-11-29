package com.arrheniq.scheduling;

import java.util.Locale;

/**
 * The barcode value of a time point's samples: study ID and time point number, e.g. {@code 260001-03} for the
 * fourth time point (seq 3) of study 260001. Printed on the labels (S3.5) and checked when a pull is scanned
 * (URS-INV-002, eSTAR SCANNED_UNITS): a different value blocks the pull, so a sample from the wrong study or
 * time point can't be recorded by mistake.
 */
final class SampleBarcode {

    private SampleBarcode() {
    }

    static String of(String studyCode, int seq) {
        return studyCode + "-" + String.format(Locale.ROOT, "%02d", seq);
    }

    /** True when the scanned text is this time point's barcode (surrounding spaces and letter case ignored). */
    static boolean matches(String scanned, String studyCode, int seq) {
        return scanned.trim().equalsIgnoreCase(of(studyCode, seq));
    }
}
