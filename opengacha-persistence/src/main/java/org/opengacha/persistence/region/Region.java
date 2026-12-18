package org.opengacha.persistence.region;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.regex.Pattern;
import org.opengacha.common.id.RegionId;

/**
 * A server region: its own economy, timezone and daily reset.
 *
 * @param code short name used in configuration and APIs, e.g. {@code europe}
 * @param dailyReset local time of the daily reset in {@code timezone}, to the minute
 */
public record Region(RegionId id, String code, ZoneId timezone, LocalTime dailyReset) {

    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9_]{0,31}");

    public Region {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(timezone, "timezone");
        Objects.requireNonNull(dailyReset, "dailyReset");
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("Region code must match [a-z][a-z0-9_]{0,31}, got: " + code);
        }
        if (dailyReset.getSecond() != 0 || dailyReset.getNano() != 0) {
            throw new IllegalArgumentException("Daily reset must be a whole minute, got: " + dailyReset);
        }
    }
}
