package vn.flinters.aggregator.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

/**
 * Zero-allocation ASCII field parsers and calendar date validator operating directly on byte slices.
 */
final class AsciiFieldParser {

    static final long NEGATIVE_VALUE = -1L;
    static final long INVALID_NUMBER = -2L;

    private static final int MAX_SAFE_LONG_DIGITS = 18;
    private static final int MAX_FAST_INT_DIGITS = 13;
    private static final int MAX_FAST_FRAC_DIGITS = 4;
    private static final long[] POW10 = {1L, 10L, 100L, 1_000L, 10_000L};

    enum SpendStatus {
        OK_SCALED,
        OK_BIG_DECIMAL,
        NEGATIVE,
        INVALID
    }

    static final class SpendResult {
        long scaledValue;
        int scale;
        BigDecimal fallbackValue;
    }

    private AsciiFieldParser() {
    }

    static int trimStart(byte[] buf, int start, int end) {
        int i = start;
        while (i < end && (buf[i] & 0xff) <= ' ') {
            i++;
        }
        return i;
    }

    static int trimEnd(byte[] buf, int start, int end) {
        int i = end;
        while (i > start && (buf[i - 1] & 0xff) <= ' ') {
            i--;
        }
        return i;
    }

    static boolean isValidIsoDate(byte[] buf, int start, int end) {
        if (end - start != 10 || buf[start + 4] != '-' || buf[start + 7] != '-') {
            return false;
        }

        int y0 = buf[start] - '0';
        int y1 = buf[start + 1] - '0';
        int y2 = buf[start + 2] - '0';
        int y3 = buf[start + 3] - '0';
        int m0 = buf[start + 5] - '0';
        int m1 = buf[start + 6] - '0';
        int d0 = buf[start + 8] - '0';
        int d1 = buf[start + 9] - '0';

        if (!isDigit(y0) || !isDigit(y1) || !isDigit(y2) || !isDigit(y3)
                || !isDigit(m0) || !isDigit(m1) || !isDigit(d0) || !isDigit(d1)) {
            return false;
        }

        int year = y0 * 1000 + y1 * 100 + y2 * 10 + y3;
        int month = m0 * 10 + m1;
        int day = d0 * 10 + d1;

        if (year < 1 || month < 1 || month > 12 || day < 1) {
            return false;
        }

        return day <= maxDaysInMonth(year, month);
    }

    /**
     * Parses an ASCII integer into a non-negative {@code long}, returning {@link #NEGATIVE_VALUE}
     * for valid negative integers or {@link #INVALID_NUMBER} on syntax/overflow errors.
     */
    static long parseNonNegativeLong(byte[] buf, int start, int end) {
        if (start >= end) {
            return INVALID_NUMBER;
        }

        int i = start;
        byte first = buf[i];
        if (first >= '0' && first <= '9' && (end - i) <= MAX_SAFE_LONG_DIGITS) {
            long value = first - '0';
            for (i++; i < end; i++) {
                int digit = buf[i] - '0';
                if (!isDigit(digit)) {
                    return INVALID_NUMBER;
                }
                value = value * 10L + digit;
            }
            return value;
        }

        return parseLongSlowPath(buf, start, end);
    }

    private static long parseLongSlowPath(byte[] buf, int start, int end) {
        int i = start;
        boolean negative = false;
        byte first = buf[i];
        if (first == '-') {
            negative = true;
            i++;
        } else if (first == '+') {
            i++;
        }

        if (i >= end) {
            return INVALID_NUMBER;
        }

        if (negative) {
            long negValue = 0L;
            for (; i < end; i++) {
                int digit = buf[i] - '0';
                if (!isDigit(digit) || negValue < (Long.MIN_VALUE + digit) / 10L) {
                    return INVALID_NUMBER;
                }
                negValue = negValue * 10L - digit;
            }
            return negValue == 0L ? 0L : NEGATIVE_VALUE;
        }

        long value = 0L;
        for (; i < end; i++) {
            int digit = buf[i] - '0';
            if (!isDigit(digit) || value > (Long.MAX_VALUE - digit) / 10L) {
                return INVALID_NUMBER;
            }
            value = value * 10L + digit;
        }
        return value;
    }

    /**
     * Parses a decimal USD spend field into {@code out.scaledValue} (scaled by {@code 10^4})
     * without heap allocations on standard decimals, falling back to {@link BigDecimal}
     * only when precision or exponent syntax requires it.
     */
    static SpendStatus parseSpend(byte[] buf, int start, int end, SpendResult out) {
        if (start >= end) {
            return SpendStatus.INVALID;
        }

        int i = start;
        boolean negative = false;
        byte first = buf[i];
        if (first == '-') {
            negative = true;
            i++;
        } else if (first == '+') {
            i++;
        }

        if (i >= end) {
            return SpendStatus.INVALID;
        }

        long intPart = 0L;
        int intDigits = 0;
        long fracPart = 0L;
        int fracDigits = 0;
        boolean seenDot = false;
        boolean needsBigDecimalFallback = false;

        for (; i < end; i++) {
            byte b = buf[i];
            int digit = b - '0';
            if (isDigit(digit)) {
                if (!seenDot) {
                    intDigits++;
                    if (intDigits <= MAX_FAST_INT_DIGITS) {
                        intPart = intPart * 10L + digit;
                    } else {
                        needsBigDecimalFallback = true;
                    }
                } else {
                    fracDigits++;
                    if (fracDigits <= MAX_FAST_FRAC_DIGITS) {
                        fracPart = fracPart * 10L + digit;
                    } else {
                        needsBigDecimalFallback = true;
                    }
                }
            } else if (b == '.' && !seenDot) {
                seenDot = true;
            } else if (b == 'e' || b == 'E') {
                return parseSpendFallback(buf, start, end, out);
            } else {
                return SpendStatus.INVALID;
            }
        }

        if (intDigits == 0 && fracDigits == 0) {
            return SpendStatus.INVALID;
        }

        if (needsBigDecimalFallback) {
            return parseSpendFallback(buf, start, end, out);
        }

        long scaled = intPart * 10_000L + fracPart * POW10[MAX_FAST_FRAC_DIGITS - fracDigits];
        if (negative && scaled > 0L) {
            return SpendStatus.NEGATIVE;
        }

        out.scaledValue = scaled;
        out.scale = fracDigits;
        return SpendStatus.OK_SCALED;
    }

    private static SpendStatus parseSpendFallback(byte[] buf, int start, int end, SpendResult out) {
        String raw = new String(buf, start, end - start, StandardCharsets.UTF_8);
        final BigDecimal bd;
        try {
            bd = new BigDecimal(raw);
        } catch (NumberFormatException e) {
            return SpendStatus.INVALID;
        }
        if (bd.signum() < 0) {
            return SpendStatus.NEGATIVE;
        }
        out.fallbackValue = bd;
        return SpendStatus.OK_BIG_DECIMAL;
    }

    private static boolean isDigit(int d) {
        return Integer.compareUnsigned(d, 9) <= 0;
    }

    private static int maxDaysInMonth(int year, int month) {
        return switch (month) {
            case 4, 6, 9, 11 -> 30;
            case 2 -> isLeapYear(year) ? 29 : 28;
            default -> 31;
        };
    }

    private static boolean isLeapYear(int year) {
        return (year & 3) == 0 && (year % 100 != 0 || year % 400 == 0);
    }
}
