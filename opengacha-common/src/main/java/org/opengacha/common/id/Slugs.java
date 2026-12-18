package org.opengacha.common.id;

import java.util.regex.Pattern;

/** Validation for config-defined identifiers such as {@code char_aria} or {@code premium_free}. */
final class Slugs {

    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    private Slugs() {}

    static String require(String value, String what) {
        if (value == null || !SLUG.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    what + " must match [a-z][a-z0-9_]{0,63}, got: " + value);
        }
        return value;
    }
}
