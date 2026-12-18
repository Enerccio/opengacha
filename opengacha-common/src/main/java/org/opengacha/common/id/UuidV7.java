package org.opengacha.common.id;

import java.time.Clock;
import java.util.UUID;
import org.opengacha.common.random.RandomSource;

/**
 * Version 7 UUIDs (RFC 9562): a 48-bit millisecond timestamp followed by random bits. They sort by
 * creation time, which keeps database indexes compact.
 */
public final class UuidV7 {

    private UuidV7() {}

    public static UUID next(Clock clock, RandomSource random) {
        long millis = clock.millis();
        if (millis < 0 || millis >>> 48 != 0) {
            throw new IllegalStateException("Clock is outside the UUIDv7 range: " + millis);
        }
        long randA = random.nextLong() & 0xFFFL;
        long randB = random.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL;
        long most = (millis << 16) | 0x7000L | randA;
        long least = 0x8000_0000_0000_0000L | randB;
        return new UUID(most, least);
    }
}
