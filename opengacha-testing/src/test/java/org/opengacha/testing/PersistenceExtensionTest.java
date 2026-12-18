package org.opengacha.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.opengacha.persistence.jooq.Tables.PLAYER;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.TransactionRunner;

@PersistenceTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PersistenceExtensionTest {

    @Test
    @Order(1)
    void createsRegionsAndPlayersWithPredictableIds(TestData data, DSLContext dsl) {
        PlayerId first = data.player();
        PlayerId second = data.player();
        RegionId asia = data.region("asia", "Asia/Tokyo");
        PlayerId third = data.player(asia, "STREAMER");

        assertThat(data.region()).isEqualTo(new RegionId(1));
        assertThat(first).isEqualTo(PlayerId.of(new RegionId(1), 1));
        assertThat(second).isEqualTo(PlayerId.of(new RegionId(1), 2));
        assertThat(asia).isEqualTo(new RegionId(2));
        assertThat(third.region()).isEqualTo(asia);
        assertThat(dsl.fetchCount(REGION)).isEqualTo(2);
        assertThat(dsl.fetchCount(PLAYER)).isEqualTo(3);
        assertThat(dsl.fetchValue(PLAYER.ACCOUNT_CLASS, PLAYER.PLAYER_ID.eq(third.value())))
                .isEqualTo("STREAMER");
    }

    @Test
    @Order(2)
    void everyTestStartsFromAnEmptySchema(TestData data, DSLContext dsl) {
        assertThat(dsl.fetchCount(REGION)).as("rows from the previous test are gone").isZero();
        assertThat(dsl.fetchCount(PLAYER)).isZero();

        assertThat(data.player()).as("IDs start over").isEqualTo(PlayerId.of(new RegionId(1), 1));
    }

    @Test
    void theSchemaIsMigrated(DSLContext dsl) {
        Integer applied = dsl.fetchOne("select count(*) from flyway_schema_history where success")
                .get(0, Integer.class);

        assertThat(applied).isGreaterThanOrEqualTo(2);
    }

    @Test
    void testDataUsesTheTestClock(TestData data, MutableClock clock, Clock sameClock, DSLContext dsl) {
        assertThat(sameClock).isSameAs(clock);
        clock.advance(Duration.ofDays(3));

        PlayerId player = data.player();

        OffsetDateTime createdAt = dsl.fetchValue(PLAYER.CREATED_AT, PLAYER.PLAYER_ID.eq(player.value()));
        assertThat(createdAt.toInstant()).isEqualTo(MutableClock.DEFAULT_START.plus(Duration.ofDays(3)));
    }

    @Test
    void injectedRunnerIsTheRestrictedApplicationRole(
            TransactionRunner runner, PostgresFixture fixture, TestData data) {
        PlayerId player = data.player();

        assertThat(runner).isSameAs(fixture.runner());
        String role = runner.inTransaction(tx -> tx.fetchOne("select current_user").get(0, String.class));
        assertThat(role).isEqualTo(PostgresFixture.APP_ROLE);

        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> runner.inTransaction(tx -> tx.deleteFrom(PLAYER).execute()))
                .withMessageContaining("permission denied");
        Integer deleted = fixture.owner()
                .inTransaction(tx -> tx.deleteFrom(PLAYER)
                        .where(PLAYER.PLAYER_ID.eq(player.value()))
                        .execute());
        assertThat(deleted).as("the owner may").isEqualTo(1);
    }
}
