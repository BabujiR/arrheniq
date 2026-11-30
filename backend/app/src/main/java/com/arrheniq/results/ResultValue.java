package com.arrheniq.results;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One replicate as entered (URS-RES-002): a number (negative allowed, BR-042 fixed), a qualifier, or text.
 * Qualifiers: {@code <LOQ}, {@code <LOD}, {@code ND} (not detected), {@code NT} (not tested), {@code NA} (not
 * applicable), and {@code <x} / {@code >x} with a number (e.g. {@code <0.05}). The raw input is kept as typed.
 */
public record ResultValue(@Nullable BigDecimal number, @Nullable String qualifier, @Nullable String text, String raw) {

    private static final Pattern NUMBER = Pattern.compile("[-+]?(\\d+(\\.\\d*)?|\\.\\d+)");
    private static final Pattern BOUND = Pattern.compile("([<>])\\s*([-+]?(\\d+(\\.\\d*)?|\\.\\d+))");
    private static final Pattern DECIMAL_COMMA = Pattern.compile("[-+]?\\d+,\\d+");

    /** Parses a numeric test's replicate; throws {@link IllegalArgumentException} with a readable message. */
    public static ResultValue numeric(String input) {
        String raw = input.trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("empty");
        }
        if (NUMBER.matcher(raw).matches()) {
            return new ResultValue(new BigDecimal(raw), null, null, raw);
        }
        String upper = raw.toUpperCase(Locale.ROOT).replace(" ", "");
        switch (upper) {
            case "<LOQ", "LOQ", "BLQ" -> {
                return new ResultValue(null, "LOQ", null, raw);
            }
            case "<LOD", "LOD", "BLD" -> {
                return new ResultValue(null, "LOD", null, raw);
            }
            case "ND" -> {
                return new ResultValue(null, "ND", null, raw);
            }
            case "NT" -> {
                return new ResultValue(null, "NT", null, raw);
            }
            case "NA", "N/A" -> {
                return new ResultValue(null, "NA", null, raw);
            }
            default -> {
                Matcher m = BOUND.matcher(raw);
                if (m.matches()) {
                    return new ResultValue(new BigDecimal(m.group(2)), m.group(1).equals("<") ? "LT" : "GT", null,
                            raw);
                }
                if (DECIMAL_COMMA.matcher(raw).matches()) {
                    throw new IllegalArgumentException("'" + raw + "': use a point as the decimal separator ("
                            + raw.replace(',', '.') + ")");
                }
                throw new IllegalArgumentException("'" + raw + "' is not a number or a qualifier"
                        + " (<LOQ, <LOD, ND, NT, NA, <x, >x)");
            }
        }
    }

    /** A text test's replicate (e.g. appearance). */
    public static ResultValue text(String input) {
        String raw = input.trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("empty");
        }
        return new ResultValue(null, null, raw, raw);
    }

    /** How the value is shown: the number as entered, or the qualifier ("<LOQ", "<0.05"). */
    public String display() {
        if (qualifier == null) {
            return text != null ? text : raw;
        }
        BigDecimal n = number;
        return switch (qualifier) {
            case "LOQ" -> "<LOQ";
            case "LOD" -> "<LOD";
            case "LT" -> "<" + (n == null ? "" : n.toPlainString());
            case "GT" -> ">" + (n == null ? "" : n.toPlainString());
            default -> qualifier;
        };
    }

    public boolean isNumber() {
        return qualifier == null && number != null;
    }
}
