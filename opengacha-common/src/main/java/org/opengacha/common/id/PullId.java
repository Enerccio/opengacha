package org.opengacha.common.id;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.opengacha.common.random.RandomSource;

/** ID of one roll, main or secondary. */
public record PullId(UUID value) {

    public PullId {
        Objects.requireNonNull(value, "value");
    }

    /** A new time-ordered ID. */
    public static PullId next(Clock clock, RandomSource random) {
        return new PullId(UuidV7.next(clock, random));
    }

    public static PullId parse(String text) {
        return new PullId(UUID.fromString(text));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
