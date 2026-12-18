package org.opengacha.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class MutableClockTest {

    @Test
    void staysPutUntilMoved() {
        MutableClock clock = MutableClock.at("2027-01-15T11:00:00Z");

        assertThat(clock.instant()).isEqualTo(Instant.parse("2027-01-15T11:00:00Z"));
        assertThat(clock.instant()).isEqualTo(clock.instant());
        assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
        assertThat(MutableClock.atDefaultStart().instant()).isEqualTo(MutableClock.DEFAULT_START);
    }

    @Test
    void advancesAndJumps() {
        MutableClock clock = MutableClock.at("2027-01-15T11:00:00Z");

        clock.advance(Duration.ofHours(17));
        assertThat(clock.instant()).isEqualTo(Instant.parse("2027-01-16T04:00:00Z"));
        assertThat(clock.millis()).isEqualTo(Instant.parse("2027-01-16T04:00:00Z").toEpochMilli());

        clock.set(Instant.parse("2030-06-01T00:00:00Z"));
        assertThat(clock.instant()).isEqualTo(Instant.parse("2030-06-01T00:00:00Z"));
    }

    @Test
    void refusesToRunBackwardsByAccident() {
        MutableClock clock = MutableClock.atDefaultStart();

        assertThatIllegalArgumentException().isThrownBy(() -> clock.advance(Duration.ofSeconds(-1)));
        assertThat(clock.instant()).isEqualTo(MutableClock.DEFAULT_START);
    }

    @Test
    void zonedViewMovesWithTheOriginal() {
        MutableClock clock = MutableClock.atDefaultStart();
        Clock tokyo = clock.withZone(ZoneId.of("Asia/Tokyo"));

        clock.advance(Duration.ofMinutes(5));

        assertThat(tokyo.getZone()).isEqualTo(ZoneId.of("Asia/Tokyo"));
        assertThat(tokyo.instant()).isEqualTo(clock.instant());
    }
}
