package org.opengacha.common.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.opengacha.common.random.RandomSource;
import org.opengacha.common.random.SecureRandomSource;

class UuidV7Test {

    private static final Instant NOW = Instant.parse("2027-01-15T11:00:00.123Z");

    @Test
    void carriesVersionVariantAndTimestamp() {
        UUID uuid = UuidV7.next(Clock.fixed(NOW, ZoneOffset.UTC), new SecureRandomSource());

        assertThat(uuid.version()).isEqualTo(7);
        assertThat(uuid.variant()).isEqualTo(2);
        assertThat(uuid.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
    }

    @Test
    void laterTimestampsSortLater() {
        RandomSource allOnes = constant(-1L);
        RandomSource allZeros = constant(0L);

        UUID earlier = UuidV7.next(Clock.fixed(NOW, ZoneOffset.UTC), allOnes);
        UUID later = UuidV7.next(Clock.fixed(NOW.plusMillis(1), ZoneOffset.UTC), allZeros);

        assertThat(earlier.toString()).isLessThan(later.toString());
    }

    @Test
    void randomBitsNeverOverwriteVersionOrVariant() {
        UUID uuid = UuidV7.next(Clock.fixed(NOW, ZoneOffset.UTC), constant(-1L));

        assertThat(uuid.version()).isEqualTo(7);
        assertThat(uuid.variant()).isEqualTo(2);
        assertThat(uuid.getMostSignificantBits() & 0xFFFL).isEqualTo(0xFFFL);
    }

    @Test
    void idsUseIt() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        assertThat(PullId.next(clock, new SecureRandomSource()).value().version()).isEqualTo(7);
        assertThat(TxnId.next(clock, new SecureRandomSource()).value().version()).isEqualTo(7);
    }

    @Test
    void rejectsClockBeforeEpoch() {
        Clock beforeEpoch = Clock.fixed(Instant.parse("1969-12-31T23:59:59Z"), ZoneOffset.UTC);

        assertThatIllegalStateException().isThrownBy(() -> UuidV7.next(beforeEpoch, constant(0L)));
    }

    private static RandomSource constant(long value) {
        return new RandomSource() {
            @Override
            public int nextInt(int bound) {
                return 0;
            }

            @Override
            public long nextLong() {
                return value;
            }
        };
    }
}
