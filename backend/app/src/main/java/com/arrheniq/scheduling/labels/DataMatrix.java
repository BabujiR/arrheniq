package com.arrheniq.scheduling.labels;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Data Matrix ECC 200 encoder (ISO/IEC 16022) for sample labels (URS-LBL-002): ASCII encodation (two digits per
 * codeword), Reed-Solomon error correction over GF(256) with the polynomial 301, the standard module placement
 * and the L-shaped finder pattern. Square symbols with one data region, 10×10 up to 26×26 (up to 44 data
 * codewords, e.g. about 40 characters of text): plenty for a study ID and time point. The smallest symbol that
 * fits is used. Answers {@code [row][column]}, {@code true} = dark, without the quiet zone (one module wide).
 */
public final class DataMatrix {

    /** size, data codewords, error correction codewords (single-region square symbols). */
    private static final int[][] SIZES = {
        {10, 3, 5}, {12, 5, 7}, {14, 8, 10}, {16, 12, 12}, {18, 18, 14}, {20, 22, 18}, {22, 30, 20},
        {24, 36, 24}, {26, 44, 28},
    };
    private static final int[] EXP = new int[255];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if (x >= 256) {
                x ^= 301;
            }
        }
    }

    private DataMatrix() {
    }

    public static boolean[][] encode(String text) {
        List<Integer> data = asciiCodewords(text);
        int[] size = null;
        for (int[] s : SIZES) {
            if (s[1] >= data.size()) {
                size = s;
                break;
            }
        }
        if (size == null) {
            throw new IllegalArgumentException("too much data for a 26x26 Data Matrix: " + text.length() + " characters");
        }
        int dataCount = size[1];
        pad(data, dataCount);
        int[] codewords = new int[dataCount + size[2]];
        for (int i = 0; i < dataCount; i++) {
            codewords[i] = data.get(i);
        }
        int[] ecc = reedSolomon(codewords, dataCount, size[2]);
        System.arraycopy(ecc, 0, codewords, dataCount, ecc.length);

        int n = size[0] - 2;                     // the data region (inside the finder pattern)
        int[][] region = place(codewords, n, n);
        boolean[][] symbol = new boolean[size[0]][size[0]];
        int last = size[0] - 1;
        for (int r = 0; r < size[0]; r++) {
            for (int c = 0; c < size[0]; c++) {
                if (r == last || c == 0) {
                    symbol[r][c] = true;                       // solid L: left column and bottom row
                } else if (r == 0) {
                    symbol[r][c] = c % 2 == 0;                 // top: alternating, dark at the left
                } else if (c == last) {
                    symbol[r][c] = (last - r) % 2 == 0;        // right: alternating, dark at the bottom
                } else {
                    symbol[r][c] = region[r - 1][c - 1] == 1;
                }
            }
        }
        return symbol;
    }

    /** ASCII encodation: digit pairs as 130 + value, other characters as value + 1, Latin-1 above 127 shifted. */
    static List<Integer> asciiCodewords(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            if (isDigit(b) && i + 1 < bytes.length && isDigit(bytes[i + 1] & 0xFF)) {
                out.add(130 + (b - '0') * 10 + ((bytes[i + 1] & 0xFF) - '0'));
                i++;
            } else if (b > 127) {
                out.add(235);                                  // upper shift
                out.add(b - 127);
            } else {
                out.add(b + 1);
            }
        }
        return out;
    }

    /** Pad: 129 first, then the 253-state randomised pad codewords. */
    private static void pad(List<Integer> data, int capacity) {
        if (data.size() < capacity) {
            data.add(129);
        }
        while (data.size() < capacity) {
            int position = data.size() + 1;
            int value = 129 + ((149 * position) % 253) + 1;
            data.add(value > 254 ? value - 254 : value);
        }
    }

    static int[] reedSolomon(int[] codewords, int dataCount, int eccCount) {
        // generator polynomial (x - a^1)(x - a^2)...(x - a^n), coefficients highest power first
        int[] gen = {1};
        for (int i = 1; i <= eccCount; i++) {
            int[] next = new int[gen.length + 1];
            for (int j = 0; j < gen.length; j++) {
                next[j] ^= gen[j];
                next[j + 1] ^= multiply(gen[j], EXP[i]);
            }
            gen = next;
        }
        int[] ecc = new int[eccCount];
        for (int i = 0; i < dataCount; i++) {
            int factor = codewords[i] ^ ecc[0];
            for (int j = 0; j < eccCount - 1; j++) {
                ecc[j] = ecc[j + 1] ^ multiply(factor, gen[j + 1]);
            }
            ecc[eccCount - 1] = multiply(factor, gen[eccCount]);
        }
        return ecc;
    }

    private static int multiply(int a, int b) {
        return a == 0 || b == 0 ? 0 : EXP[(LOG[a] + LOG[b]) % 255];
    }

    // ------------------------------------------------------------------ module placement (ISO/IEC 16022 annex F)

    private static int[][] place(int[] codewords, int rows, int cols) {
        int[][] m = new int[rows][cols];
        for (int[] row : m) {
            java.util.Arrays.fill(row, -1);
        }
        Placer p = new Placer(m, rows, cols, codewords);
        int row = 4;
        int col = 0;
        do {
            if (row == rows && col == 0) {
                p.corner1();
            }
            if (row == rows - 2 && col == 0 && cols % 4 != 0) {
                p.corner2();
            }
            if (row == rows - 2 && col == 0 && cols % 8 == 4) {
                p.corner3();
            }
            if (row == rows + 4 && col == 2 && cols % 8 == 0) {
                p.corner4();
            }
            do {
                if (row < rows && col >= 0 && m[row][col] < 0) {
                    p.utah(row, col);
                }
                row -= 2;
                col += 2;
            } while (row >= 0 && col < cols);
            row += 1;
            col += 3;
            do {
                if (row >= 0 && col < cols && m[row][col] < 0) {
                    p.utah(row, col);
                }
                row += 2;
                col -= 2;
            } while (row < rows && col >= 0);
            row += 3;
            col += 1;
        } while (row < rows || col < cols);
        // the bottom-right 2x2 is fixed when it wasn't filled
        if (m[rows - 1][cols - 1] < 0) {
            m[rows - 1][cols - 1] = 1;
            m[rows - 2][cols - 2] = 1;
            m[rows - 1][cols - 2] = 0;
            m[rows - 2][cols - 1] = 0;
        }
        return m;
    }

    private static final class Placer {
        private final int[][] m;
        private final int rows;
        private final int cols;
        private final int[] codewords;
        private int next;

        Placer(int[][] m, int rows, int cols, int[] codewords) {
            this.m = m;
            this.rows = rows;
            this.cols = cols;
            this.codewords = codewords;
        }

        private void module(int row, int col, int value, int bit) {
            int r = row;
            int c = col;
            if (r < 0) {
                r += rows;
                c += 4 - ((rows + 4) % 8);
            }
            if (c < 0) {
                c += cols;
                r += 4 - ((cols + 4) % 8);
            }
            m[r][c] = (value >> (7 - bit)) & 1;
        }

        void utah(int row, int col) {
            int v = codewords[next++];
            module(row - 2, col - 2, v, 0);
            module(row - 2, col - 1, v, 1);
            module(row - 1, col - 2, v, 2);
            module(row - 1, col - 1, v, 3);
            module(row - 1, col, v, 4);
            module(row, col - 2, v, 5);
            module(row, col - 1, v, 6);
            module(row, col, v, 7);
        }

        void corner1() {
            int v = codewords[next++];
            module(rows - 1, 0, v, 0);
            module(rows - 1, 1, v, 1);
            module(rows - 1, 2, v, 2);
            module(0, cols - 2, v, 3);
            module(0, cols - 1, v, 4);
            module(1, cols - 1, v, 5);
            module(2, cols - 1, v, 6);
            module(3, cols - 1, v, 7);
        }

        void corner2() {
            int v = codewords[next++];
            module(rows - 3, 0, v, 0);
            module(rows - 2, 0, v, 1);
            module(rows - 1, 0, v, 2);
            module(0, cols - 4, v, 3);
            module(0, cols - 3, v, 4);
            module(0, cols - 2, v, 5);
            module(0, cols - 1, v, 6);
            module(1, cols - 1, v, 7);
        }

        void corner3() {
            int v = codewords[next++];
            module(rows - 3, 0, v, 0);
            module(rows - 2, 0, v, 1);
            module(rows - 1, 0, v, 2);
            module(0, cols - 2, v, 3);
            module(0, cols - 1, v, 4);
            module(1, cols - 1, v, 5);
            module(2, cols - 1, v, 6);
            module(3, cols - 1, v, 7);
        }

        void corner4() {
            int v = codewords[next++];
            module(rows - 1, 0, v, 0);
            module(rows - 1, cols - 1, v, 1);
            module(0, cols - 3, v, 2);
            module(0, cols - 2, v, 3);
            module(0, cols - 1, v, 4);
            module(1, cols - 3, v, 5);
            module(1, cols - 2, v, 6);
            module(1, cols - 1, v, 7);
        }
    }

    private static boolean isDigit(int b) {
        return b >= '0' && b <= '9';
    }
}
