package org.opengacha.console.ui;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.jspecify.annotations.Nullable;

/** Text forms the console shows. */
public final class Format {

    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private Format() {}

    /** An instant in UTC to the minute; empty for null. */
    public static String at(@Nullable Instant instant) {
        return instant == null ? "" : AT.format(instant) + " UTC";
    }

    public static String orEmpty(@Nullable Object value) {
        return value == null ? "" : value.toString();
    }
}
