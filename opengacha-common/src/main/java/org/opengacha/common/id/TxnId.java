package org.opengacha.common.id;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.opengacha.common.random.RandomSource;

/** ID of one ledger transaction. */
public record TxnId(UUID value) {

    public TxnId {
        Objects.requireNonNull(value, "value");
    }

    /** A new time-ordered ID. */
    public static TxnId next(Clock clock, RandomSource random) {
        return new TxnId(UuidV7.next(clock, random));
    }

    public static TxnId parse(String text) {
        return new TxnId(UUID.fromString(text));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
