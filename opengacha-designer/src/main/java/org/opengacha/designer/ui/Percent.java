package org.opengacha.designer.ui;

import java.math.BigDecimal;

/** Rates as people read them. Files hold whole parts per million, such as {@code 6_000} for 0.6 %. */
final class Percent {

    private static final BigDecimal PER_PERCENT = BigDecimal.valueOf(10_000);

    private Percent() {}

    /** The file's value as a percentage; anything that is not a number, such as {@code remainder}, as it is. */
    static String show(String raw) {
        try {
            return of(Long.parseLong(raw.replace("_", "")));
        } catch (NumberFormatException e) {
            return raw;
        }
    }

    static String of(long ppm) {
        return BigDecimal.valueOf(ppm).divide(PER_PERCENT).stripTrailingZeros().toPlainString();
    }

    /**
     * What to write for a percentage typed in; other text as it is.
     *
     * @throws IllegalArgumentException for more than four decimals, which files can't hold
     */
    static String read(String typed) {
        String text = typed.strip().replace("%", "").strip().replace(',', '.');
        BigDecimal percent;
        try {
            percent = new BigDecimal(text);
        } catch (NumberFormatException e) {
            return typed.strip();
        }
        if (percent.abs().compareTo(BigDecimal.valueOf(1_000_000)) > 0) {
            throw new IllegalArgumentException("Too large");
        }
        try {
            return number(percent.multiply(PER_PERCENT).longValueExact());
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("At most four decimals: a rate is a whole number of parts per million");
        }
    }

    /** With underscores, as the example files have it. */
    static String number(long value) {
        return String.format(java.util.Locale.ROOT, "%,d", value).replace(',', '_');
    }
}
