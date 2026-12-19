package org.opengacha.shop;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import org.opengacha.config.ShopDef;

/**
 * The limit period a moment falls in, in a region's time: days start at the region's daily reset,
 * weeks on Monday and months on the 1st, each at the daily reset.
 */
final class LimitPeriod {

    static final String ALL = "all";

    private LimitPeriod() {}

    static String of(ShopDef.Reset reset, Instant at, ZoneId zone, LocalTime dailyReset) {
        if (reset == ShopDef.Reset.NEVER) {
            return ALL;
        }
        // the local date-time minus the reset time gives the day the moment counts towards
        LocalDate day = at.atZone(zone).toLocalDateTime().minusHours(dailyReset.getHour())
                .minusMinutes(dailyReset.getMinute()).minusSeconds(dailyReset.getSecond()).toLocalDate();
        return switch (reset) {
            case DAILY -> day.toString();
            case WEEKLY -> String.format("%d-W%02d", day.get(IsoFields.WEEK_BASED_YEAR), day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            case MONTHLY -> day.format(DateTimeFormatter.ofPattern("yyyy-MM"));
            case NEVER -> ALL;
        };
    }
}
