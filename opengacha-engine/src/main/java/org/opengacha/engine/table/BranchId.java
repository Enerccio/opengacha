package org.opengacha.engine.table;

import java.util.regex.Pattern;

/** Name of a branch in a {@link Distribution.Split}, such as {@code character} or {@code weapon}. */
public record BranchId(String value) {

    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    public BranchId {
        if (value == null || !SLUG.matcher(value).matches()) {
            throw new IllegalArgumentException("Branch ID must match [a-z][a-z0-9_]{0,63}, got: " + value);
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
