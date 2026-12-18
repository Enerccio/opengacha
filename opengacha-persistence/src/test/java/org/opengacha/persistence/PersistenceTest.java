package org.opengacha.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.opengacha.persistence.jooq.Tables.IDEMPOTENCY;
import static org.opengacha.persistence.jooq.Tables.PLAYER;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.IdempotencyKey;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class PersistenceTest {

    private static final String APP_ROLE = "opengacha_app";
    private static final String APP_PASSWORD = "app-test";
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2027-01-15T11:00:00Z");
    private static final RegionId REGION_ID = new RegionId(1);
    private static final PlayerId PLAYER_ID = PlayerId.of(REGION_ID, 1);

    private static PostgreSQLContainer postgres;
    private static TransactionRunner owner;
    private static TransactionRunner app;

    private final IdempotencyStore idempotency =
            new IdempotencyStore(Clock.fixed(Instant.from(NOW), ZoneOffset.UTC));

    @BeforeAll
    static void startDatabase() {
        postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));
        postgres.start();

        DataSource ownerDataSource = dataSource(postgres.getUsername(), postgres.getPassword());
        owner = new TransactionRunner(ownerDataSource);
        owner.inTransaction(
                dsl -> dsl.execute("create role " + APP_ROLE + " login password '" + APP_PASSWORD + "'"));

        Flyway.configure()
                .dataSource(ownerDataSource)
                .placeholders(Map.of("approle", APP_ROLE))
                .load()
                .migrate();

        app = new TransactionRunner(dataSource(APP_ROLE, APP_PASSWORD));
    }

    @AfterAll
    static void stopDatabase() {
        postgres.stop();
    }

    @BeforeEach
    void resetData() {
        owner.inTransaction(dsl -> {
            dsl.truncate(IDEMPOTENCY, PLAYER, REGION).cascade().execute();
            dsl.insertInto(REGION)
                    .set(REGION.REGION_ID, (short) REGION_ID.value())
                    .set(REGION.CODE, "europe")
                    .set(REGION.TIMEZONE, "Europe/Berlin")
                    .set(REGION.DAILY_RESET, LocalTime.of(4, 0))
                    .set(REGION.CREATED_AT, NOW)
                    .execute();
            insertPlayer(dsl, PLAYER_ID);
            return null;
        });
    }

    @Test
    void commitsWhenTheWorkReturns() {
        PlayerId second = PlayerId.of(REGION_ID, 2);

        app.inTransaction(dsl -> insertPlayer(dsl, second));

        assertThat(playerCount()).isEqualTo(2);
    }

    @Test
    void rollsBackWhenTheWorkThrows() {
        PlayerId second = PlayerId.of(REGION_ID, 2);

        assertThatIllegalStateException()
                .isThrownBy(() -> app.inTransaction(dsl -> {
                    insertPlayer(dsl, second);
                    throw new IllegalStateException("boom");
                }))
                .withMessage("boom");

        assertThat(playerCount()).isEqualTo(1);
    }

    @Test
    void rejectsNestedTransactions() {
        assertThatIllegalStateException()
                .isThrownBy(() -> app.inTransaction(outer -> app.inTransaction(inner -> 1)))
                .withMessageContaining("Nested");

        Integer afterwards = app.inTransaction(dsl -> 1);
        assertThat(afterwards).as("runner still usable afterwards").isEqualTo(1);
    }

    @Test
    void playerTransactionLocksTheRowAndWritesThroughJooq() {
        app.inPlayerTransaction(PLAYER_ID, tx -> {
            assertThat(tx.playerId()).isEqualTo(PLAYER_ID);

            // another connection cannot take the same player's lock while this transaction is open
            Throwable otherConnection = CompletableFuture.supplyAsync(PersistenceTest::tryLockPlayerWithoutWaiting)
                    .join();
            assertThat(otherConnection)
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("could not obtain lock");

            return tx.dsl()
                    .update(PLAYER)
                    .set(PLAYER.ACCOUNT_CLASS, "TESTER")
                    .where(PLAYER.PLAYER_ID.eq(PLAYER_ID.value()))
                    .execute();
        });

        assertThat(accountClass(PLAYER_ID)).isEqualTo("TESTER");
        assertThat(tryLockPlayerWithoutWaiting()).as("lock is released after commit").isNull();
    }

    private static @Nullable Throwable tryLockPlayerWithoutWaiting() {
        try {
            owner.inTransaction(dsl -> dsl.select(PLAYER.PLAYER_ID)
                    .from(PLAYER)
                    .where(PLAYER.PLAYER_ID.eq(PLAYER_ID.value()))
                    .forUpdate()
                    .noWait()
                    .fetch());
            return null;
        } catch (RuntimeException e) {
            return e;
        }
    }

    @Test
    void playerTransactionRollsBackCleanly() {
        assertThatIllegalStateException().isThrownBy(() -> app.inPlayerTransaction(PLAYER_ID, tx -> {
            tx.dsl()
                    .update(PLAYER)
                    .set(PLAYER.ACCOUNT_CLASS, "STAFF")
                    .where(PLAYER.PLAYER_ID.eq(PLAYER_ID.value()))
                    .execute();
            throw new IllegalStateException("boom");
        }));

        assertThat(accountClass(PLAYER_ID)).isEqualTo("PLAYER");
    }

    @Test
    void playerTransactionFailsForAnUnknownPlayer() {
        PlayerId unknown = PlayerId.of(REGION_ID, 999);

        assertThatExceptionOfType(DomainException.class)
                .isThrownBy(() -> app.inPlayerTransaction(unknown, tx -> 1))
                .satisfies(e -> assertThat(e.error())
                        .isEqualTo(new DomainError.NotFound("Player", unknown.toString())));
    }

    @Test
    void idempotentRequestRunsOnceAndReplaysItsResponse() {
        IdempotencyKey key = new IdempotencyKey("pull-1");
        RequestHash hash = RequestHash.of("pull|banner=limited|count=10");
        AtomicInteger runs = new AtomicInteger();

        String first = app.inPlayerTransaction(
                PLAYER_ID, tx -> idempotency.execute(tx, key, hash, () -> "result-" + runs.incrementAndGet()));
        String second = app.inPlayerTransaction(
                PLAYER_ID, tx -> idempotency.execute(tx, key, hash, () -> "result-" + runs.incrementAndGet()));

        assertThat(first).isEqualTo("result-1");
        assertThat(second).isEqualTo("result-1");
        assertThat(runs).hasValue(1);
    }

    @Test
    void idempotencyKeyReusedForADifferentRequestIsRejected() {
        IdempotencyKey key = new IdempotencyKey("pull-1");
        app.inPlayerTransaction(
                PLAYER_ID, tx -> idempotency.execute(tx, key, RequestHash.of("count=10"), () -> "ten"));

        assertThatExceptionOfType(DomainException.class)
                .isThrownBy(() -> app.inPlayerTransaction(
                        PLAYER_ID, tx -> idempotency.execute(tx, key, RequestHash.of("count=1"), () -> "one")))
                .satisfies(e -> assertThat(e.error()).isInstanceOf(DomainError.Conflict.class));
    }

    @Test
    void idempotencyKeysAreScopedToThePlayer() {
        PlayerId other = PlayerId.of(REGION_ID, 2);
        owner.inTransaction(dsl -> insertPlayer(dsl, other));
        IdempotencyKey key = new IdempotencyKey("pull-1");
        RequestHash hash = RequestHash.of("count=10");

        app.inPlayerTransaction(PLAYER_ID, tx -> idempotency.execute(tx, key, hash, () -> "mine"));
        String theirs = app.inPlayerTransaction(other, tx -> idempotency.execute(tx, key, hash, () -> "theirs"));

        assertThat(theirs).isEqualTo("theirs");
    }

    @Test
    void rolledBackRequestStoresNothing() {
        IdempotencyKey key = new IdempotencyKey("pull-1");
        RequestHash hash = RequestHash.of("count=10");

        assertThatIllegalStateException().isThrownBy(() -> app.inPlayerTransaction(PLAYER_ID, tx -> {
            idempotency.execute(tx, key, hash, () -> "lost");
            throw new IllegalStateException("boom");
        }));
        String retry = app.inPlayerTransaction(PLAYER_ID, tx -> idempotency.execute(tx, key, hash, () -> "kept"));

        assertThat(retry).isEqualTo("kept");
    }

    @Test
    void applicationRoleCannotRewriteHistoryOrChangeTheSchema() {
        app.inPlayerTransaction(
                PLAYER_ID,
                tx -> idempotency.execute(tx, new IdempotencyKey("k"), RequestHash.of("r"), () -> "stored"));

        assertPermissionDenied(dsl -> dsl.update(IDEMPOTENCY).set(IDEMPOTENCY.RESPONSE, "forged").execute());
        assertPermissionDenied(dsl -> dsl.deleteFrom(IDEMPOTENCY).execute());
        assertPermissionDenied(dsl -> dsl.deleteFrom(PLAYER).execute());
        assertPermissionDenied(dsl -> dsl.deleteFrom(REGION).execute());
        assertPermissionDenied(dsl -> dsl.execute("create table sneaky (id int)"));
        assertPermissionDenied(dsl -> dsl.execute("drop table idempotency"));
    }

    private static void assertPermissionDenied(TransactionWork<Integer> work) {
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> app.inTransaction(work))
                .withMessageMatching("(?s).*(permission denied|must be owner).*");
    }

    private static int insertPlayer(DSLContext dsl, PlayerId id) {
        return dsl.insertInto(PLAYER)
                .set(PLAYER.PLAYER_ID, id.value())
                .set(PLAYER.REGION_ID, (short) id.region().value())
                .set(PLAYER.ACCOUNT_CLASS, "PLAYER")
                .set(PLAYER.CREATED_AT, NOW)
                .set(PLAYER.UPDATED_AT, NOW)
                .execute();
    }

    private static int playerCount() {
        return owner.inTransaction(dsl -> dsl.fetchCount(PLAYER));
    }

    private static String accountClass(PlayerId id) {
        return owner.inTransaction(dsl -> dsl.select(PLAYER.ACCOUNT_CLASS)
                .from(PLAYER)
                .where(PLAYER.PLAYER_ID.eq(id.value()))
                .fetchSingle()
                .value1());
    }

    private static DataSource dataSource(String user, String password) {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(user);
        dataSource.setPassword(password);
        return dataSource;
    }
}
