package com.arrheniq.scheduling.labels;

import java.util.ArrayList;
import java.util.List;

/**
 * Code 128 barcode encoder (ISO/IEC 15417) for sample labels (URS-LBL-002). Code set B for text, code set C
 * (two digits per symbol) for runs of digits, which keeps study barcodes such as {@code 260001-03} short.
 * Answers the modules left to right: {@code true} = bar, without quiet zones (11 modules per symbol, 13 for STOP).
 */
public final class Code128 {

    /** Bar/space widths of symbols 0..106 (106 = STOP). */
    private static final String[] PATTERNS = {
            "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
            "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
            "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
            "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
            "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
            "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
            "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
            "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
            "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
            "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
            "114131", "311141", "411131", "211412", "211214", "211232", "2331112"
    };
    private static final int START_B = 104;
    private static final int START_C = 105;
    private static final int CODE_B = 100;
    private static final int CODE_C = 99;
    private static final int STOP = 106;

    private Code128() {
    }

    /** The symbol values including START, check symbol and STOP. */
    static List<Integer> symbols(String text) {
        if (text.isEmpty()) {
            throw new IllegalArgumentException("nothing to encode");
        }
        for (char ch : text.toCharArray()) {
            if (ch < 32 || ch > 126) {
                throw new IllegalArgumentException("Code 128 set B/C can't encode '" + ch + "'");
            }
        }
        List<Integer> out = new ArrayList<>();
        int i = 0;
        boolean setC = digitRun(text, 0) >= 4 || (digitRun(text, 0) == text.length() && text.length() % 2 == 0);
        out.add(setC ? START_C : START_B);
        while (i < text.length()) {
            if (setC) {
                if (digitRun(text, i) >= 2) {
                    out.add(Integer.parseInt(text.substring(i, i + 2)));
                    i += 2;
                    continue;
                }
                out.add(CODE_B);
                setC = false;
            }
            int run = digitRun(text, i);
            // switch to C for an even run of 4+ digits at the end, or 6+ digits inside
            boolean atEnd = i + run == text.length();
            if ((atEnd && run >= 4) || run >= 6) {
                if (run % 2 == 1) {          // odd run: one digit in B first
                    out.add(text.charAt(i) - 32);
                    i++;
                }
                out.add(CODE_C);
                setC = true;
                continue;
            }
            out.add(text.charAt(i) - 32);
            i++;
        }
        int check = out.get(0);
        for (int k = 1; k < out.size(); k++) {
            check += out.get(k) * k;
        }
        out.add(check % 103);
        out.add(STOP);
        return out;
    }

    /** Modules left to right, {@code true} = bar. */
    public static boolean[] encode(String text) {
        List<Boolean> modules = new ArrayList<>();
        for (int symbol : symbols(text)) {
            String widths = PATTERNS[symbol];
            for (int k = 0; k < widths.length(); k++) {
                boolean bar = k % 2 == 0;
                for (int w = widths.charAt(k) - '0'; w > 0; w--) {
                    modules.add(bar);
                }
            }
        }
        boolean[] out = new boolean[modules.size()];
        for (int k = 0; k < out.length; k++) {
            out[k] = modules.get(k);
        }
        return out;
    }

    private static int digitRun(String text, int from) {
        int n = 0;
        while (from + n < text.length() && text.charAt(from + n) >= '0' && text.charAt(from + n) <= '9') {
            n++;
        }
        return n;
    }
}
