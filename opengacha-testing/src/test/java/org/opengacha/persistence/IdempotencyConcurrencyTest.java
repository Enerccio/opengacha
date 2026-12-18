package org.opengacha.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.opengacha.persistence.jooq.Tables.IDEMPOTENCY;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.opengacha.common.id.IdempotencyKey;
import org.opengacha.common.id.PlayerId;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.TestData;

/** Plan steps 1.4.3 and 1.4.4, under concurrency and as the restricted application role. */
@PersistenceTest
@Timeout(60)
class IdempotencyConcurrencyTest {

    private static final int THREADS = 12;

    private IdempotencyStore idempotency;
    private PlayerId player;

    @BeforeEach
    void setUp(Clock clock, TestData data) {
        idempotency = new IdempotencyStore(clock);
        player = data.player();
    }

    @Test
    void concurrentRetriesWithOneKeyDoTheWorkOnce(TransactionRunner runner, DSLContext dsl) throws Exception {
        IdempotencyKey key = new IdempotencyKey("pull-1");
        RequestHash hash = RequestHash.of("pull|count=10");
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        Set<String> responses = new HashSet<>();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return runner.inPlayerTransaction(
                            player, tx -> idempotency.execute(tx, key, hash, () -> "result-" + runs.incrementAndGet()));
                }));
            }
            start.countDown();
            for (Future<String> future : futures) {
                responses.add(future.get(30, TimeUnit.SECONDS));
            }
        }

        assertThat(runs).as("times the work actually ran").hasValue(1);
        assertThat(responses).containsExactly("result-1");
        assertThat(dsl.fetchCount(IDEMPOTENCY)).isEqualTo(1);
    }

    @Test
    void differentKeysEachDoTheirWork(TransactionRunner runner, DSLContext dsl) throws Exception {
        AtomicInteger runs = new AtomicInteger();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                IdempotencyKey key = new IdempotencyKey("pull-" + i);
                futures.add(executor.submit(() -> runner.inPlayerTransaction(
                        player,
                        tx -> idempotency.execute(
                                tx, key, RequestHash.of("pull|count=1"), () -> "r" + runs.incrementAndGet()))));
            }
            for (Future<String> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(runs).hasValue(THREADS);
        assertThat(dsl.fetchCount(IDEMPOTENCY)).isEqualTo(THREADS);
    }

    @Test
    void storedResponseKeepsItsOriginalTimestamp(TransactionRunner runner, MutableClock clock, DSLContext dsl) {
        IdempotencyKey key = new IdempotencyKey("pull-1");
        RequestHash hash = RequestHash.of("pull|count=10");

        runner.inPlayerTransaction(player, tx -> idempotency.execute(tx, key, hash, () -> "first"));
        clock.advance(java.time.Duration.ofHours(1));
        String replay = runner.inPlayerTransaction(player, tx -> idempotency.execute(tx, key, hash, () -> "second"));

        assertThat(replay).isEqualTo("first");
        assertThat(dsl.fetchValue(IDEMPOTENCY.CREATED_AT).toInstant()).isEqualTo(MutableClock.DEFAULT_START);
    }

    @Test
    void applicationRoleCannotChangeOrRemoveStoredResponses(TransactionRunner runner, DSLContext dsl) {
        runner.inPlayerTransaction(
                player,
                tx -> idempotency.execute(tx, new IdempotencyKey("pull-1"), RequestHash.of("r"), () -> "stored"));

        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> runner.inTransaction(
                        tx -> tx.update(IDEMPOTENCY).set(IDEMPOTENCY.RESPONSE, "forged").execute()))
                .withMessageContaining("permission denied");
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> runner.inTransaction(tx -> tx.deleteFrom(IDEMPOTENCY).execute()))
                .withMessageContaining("permission denied");
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> runner.inTransaction(tx -> tx.truncate(IDEMPOTENCY).execute()))
                .withMessageContaining("permission denied");

        assertThat(dsl.fetchValue(IDEMPOTENCY.RESPONSE)).isEqualTo("stored");
    }
}
