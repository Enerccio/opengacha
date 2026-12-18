package org.opengacha.testing;

import static org.opengacha.persistence.jooq.Tables.PLAYER;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;

/**
 * Creates the rows most tests need. IDs count up from 1, so a test's data is predictable.
 *
 * <p>Create one per test (the {@link PersistenceTest} extension does); its counters assume an
 * empty database.
 */
public final class TestData {

    private final PostgresFixture fixture;
    private final Clock clock;
    private final AtomicInteger nextRegion = new AtomicInteger(1);
    private final AtomicLong nextPlayer = new AtomicLong(1);
    private @Nullable RegionId defaultRegion;

    public TestData(PostgresFixture fixture, Clock clock) {
        this.fixture = fixture;
        this.clock = clock;
    }

    /** The default test region, created on first use. */
    public synchronized RegionId region() {
        if (defaultRegion == null) {
            defaultRegion = region("test_region", "UTC");
        }
        return defaultRegion;
    }

    /** A new region with a 04:00 daily reset. */
    public RegionId region(String code, String timezone) {
        RegionId id = new RegionId(nextRegion.getAndIncrement());
        fixture.dsl()
                .insertInto(REGION)
                .set(REGION.REGION_ID, (short) id.value())
                .set(REGION.CODE, code)
                .set(REGION.TIMEZONE, timezone)
                .set(REGION.DAILY_RESET, LocalTime.of(4, 0))
                .set(REGION.CREATED_AT, now())
                .execute();
        return id;
    }

    /** A new ordinary player in the default region. */
    public PlayerId player() {
        return player(region());
    }

    /** A new ordinary player in the given region. */
    public PlayerId player(RegionId region) {
        return player(region, "PLAYER");
    }

    /** A new player with the given account class: PLAYER, TESTER, STREAMER or STAFF. */
    public PlayerId player(RegionId region, String accountClass) {
        PlayerId id = PlayerId.of(region, nextPlayer.getAndIncrement());
        fixture.dsl()
                .insertInto(PLAYER)
                .set(PLAYER.PLAYER_ID, id.value())
                .set(PLAYER.REGION_ID, (short) region.value())
                .set(PLAYER.ACCOUNT_CLASS, accountClass)
                .set(PLAYER.CREATED_AT, now())
                .set(PLAYER.UPDATED_AT, now())
                .execute();
        return id;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
