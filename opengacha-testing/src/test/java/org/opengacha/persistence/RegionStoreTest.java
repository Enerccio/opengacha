package org.opengacha.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.region.Region;
import org.opengacha.persistence.region.RegionStore;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;

@PersistenceTest
class RegionStoreTest {

    private static final Region EUROPE =
            new Region(new RegionId(1), "europe", ZoneId.of("Europe/Berlin"), LocalTime.of(4, 0));
    private static final Region ASIA =
            new Region(new RegionId(2), "asia", ZoneId.of("Asia/Tokyo"), LocalTime.of(5, 0));

    private RegionStore store;

    @BeforeEach
    void setUp(Clock clock) {
        store = new RegionStore(clock);
    }

    @Test
    void insertsConfiguredRegions(TransactionRunner runner, DSLContext dsl) {
        synchronize(runner, EUROPE, ASIA);

        assertThat(findAll(runner)).containsExactly(EUROPE, ASIA);
        assertThat(dsl.fetchValue(REGION.CREATED_AT, REGION.REGION_ID.eq((short) 1)).toInstant())
                .isEqualTo(MutableClock.DEFAULT_START);
    }

    @Test
    void synchronizingAgainChangesNothing(TransactionRunner runner) {
        synchronize(runner, EUROPE, ASIA);
        synchronize(runner, EUROPE, ASIA);

        assertThat(findAll(runner)).containsExactly(EUROPE, ASIA);
    }

    @Test
    void updatesTimezoneAndDailyReset(TransactionRunner runner) {
        synchronize(runner, EUROPE);
        Region moved = new Region(EUROPE.id(), "europe", ZoneId.of("Europe/Lisbon"), LocalTime.of(3, 30));

        synchronize(runner, moved);

        assertThat(findAll(runner)).containsExactly(moved);
    }

    @Test
    void keepsRegionsThatAreNoLongerConfigured(TransactionRunner runner) {
        synchronize(runner, EUROPE, ASIA);

        synchronize(runner, ASIA);

        assertThat(findAll(runner)).containsExactly(EUROPE, ASIA);
    }

    @Test
    void refusesToChangeTheCodeOfAnExistingId(TransactionRunner runner) {
        synchronize(runner, EUROPE);
        Region renamed = new Region(EUROPE.id(), "emea", EUROPE.timezone(), EUROPE.dailyReset());

        assertThatIllegalStateException()
                .isThrownBy(() -> synchronize(runner, renamed))
                .withMessageContaining("is 'europe' in the database but 'emea' in the configuration");
        assertThat(findAll(runner)).containsExactly(EUROPE);
    }

    @Test
    void refusesToMoveACodeToAnotherId(TransactionRunner runner) {
        synchronize(runner, EUROPE);
        Region renumbered = new Region(new RegionId(7), "europe", EUROPE.timezone(), EUROPE.dailyReset());

        assertThatIllegalStateException()
                .isThrownBy(() -> synchronize(runner, renumbered))
                .withMessageContaining("has ID 1 in the database but ID 7 in the configuration");
    }

    @Test
    void refusesDuplicatesInTheConfiguration(TransactionRunner runner) {
        Region sameId = new Region(EUROPE.id(), "other", EUROPE.timezone(), EUROPE.dailyReset());
        Region sameCode = new Region(new RegionId(9), "europe", EUROPE.timezone(), EUROPE.dailyReset());

        assertThatIllegalStateException()
                .isThrownBy(() -> synchronize(runner, EUROPE, sameId))
                .withMessageContaining("Region ID 1 is configured more than once");
        assertThatIllegalStateException()
                .isThrownBy(() -> synchronize(runner, EUROPE, sameCode))
                .withMessageContaining("Region code 'europe' is configured more than once");
        assertThat(findAll(runner)).as("a failed synchronization changes nothing").isEmpty();
    }

    @Test
    void regionValidatesItsValues() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new Region(new RegionId(1), "Europe", ZoneId.of("UTC"), LocalTime.of(4, 0)));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new Region(new RegionId(1), "europe", ZoneId.of("UTC"), LocalTime.of(4, 0, 30)));
    }

    private void synchronize(TransactionRunner runner, Region... regions) {
        runner.inTransaction(dsl -> {
            store.synchronize(dsl, List.of(regions));
            return regions.length;
        });
    }

    private List<Region> findAll(TransactionRunner runner) {
        return runner.inTransaction(store::findAll);
    }
}
