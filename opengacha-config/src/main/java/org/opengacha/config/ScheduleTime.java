package org.opengacha.config;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * A banner start or end (design §14.4): either one instant for every region, or a local time each
 * region resolves in its own timezone.
 */
public sealed interface ScheduleTime {

    Instant in(ZoneId zone);

    /** The same instant in every region. */
    record At(Instant instant) implements ScheduleTime {
        @Override
        public Instant in(ZoneId zone) {
            return instant;
        }

        @Override
        public String toString() {
            return instant.toString();
        }
    }

    /** A wall-clock time, resolved in each region's timezone. */
    record Local(LocalDateTime time) implements ScheduleTime {
        @Override
        public Instant in(ZoneId zone) {
            return time.atZone(zone).toInstant();
        }

        @Override
        public String toString() {
            return time + " local";
        }
    }
}
