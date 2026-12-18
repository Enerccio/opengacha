package org.opengacha.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.opengacha.persistence.jooq.Tables.PLAYER;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.opengacha.common.id.PlayerId;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.TestData;

/** Plan step 1.4.2: the player lock serializes work per player, and only per player. */
@PersistenceTest
@Timeout(60)
class PlayerLockConcurrencyTest {

    private static final int THREADS = 12;

    @Test
    void transactionsOnOnePlayerRunOneAfterTheOther(TransactionRunner runner, TestData data) throws Exception {
        PlayerId player = data.player();
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return runner.inPlayerTransaction(player, tx -> {
                        maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
                        pause(15);
                        inside.decrementAndGet();
                        return completed.incrementAndGet();
                    });
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(completed).hasValue(THREADS);
        assertThat(maxInside).as("transactions inside the locked section at the same time").hasValue(1);
    }

    @Test
    void withoutTheLockTheSameWorkOverlaps(TransactionRunner runner, TestData data) throws Exception {
        // Control for the test above: proves it would notice a missing lock.
        data.player();
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        CyclicBarrier allInside = new CyclicBarrier(THREADS);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> runner.inTransaction(dsl -> {
                    maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    await(allInside);
                    inside.decrementAndGet();
                    return dsl.fetchCount(PLAYER);
                })));
            }
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(maxInside).hasValue(THREADS);
    }

    @Test
    void transactionsOnDifferentPlayersRunInParallel(TransactionRunner runner, TestData data) throws Exception {
        PlayerId first = data.player();
        PlayerId second = data.player();
        // Both transactions must be inside their locked section at once to get past the barrier.
        CyclicBarrier bothInside = new CyclicBarrier(2);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> a = executor.submit(() -> runner.inPlayerTransaction(first, tx -> await(bothInside)));
            Future<Integer> b = executor.submit(() -> runner.inPlayerTransaction(second, tx -> await(bothInside)));

            assertThat(a.get(30, TimeUnit.SECONDS)).isNotNull();
            assertThat(b.get(30, TimeUnit.SECONDS)).isNotNull();
        }
    }

    @Test
    void aWaitingTransactionSeesWhatTheLockHolderCommitted(TransactionRunner runner, TestData data)
            throws Exception {
        PlayerId player = data.player();
        CountDownLatch holderHasLock = new CountDownLatch(1);
        CountDownLatch holderMayCommit = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> holder = executor.submit(() -> runner.inPlayerTransaction(player, tx -> {
                holderHasLock.countDown();
                await(holderMayCommit);
                return tx.dsl()
                        .update(PLAYER)
                        .set(PLAYER.ACCOUNT_CLASS, "TESTER")
                        .where(PLAYER.PLAYER_ID.eq(player.value()))
                        .execute();
            }));
            assertThat(holderHasLock.await(30, TimeUnit.SECONDS)).isTrue();

            Future<String> waiter = executor.submit(() -> runner.inPlayerTransaction(player, tx -> tx.dsl()
                    .fetchValue(PLAYER.ACCOUNT_CLASS, PLAYER.PLAYER_ID.eq(player.value()))));

            pause(200);
            assertThat(waiter.isDone()).as("waiter is blocked while the holder is open").isFalse();

            holderMayCommit.countDown();
            assertThat(holder.get(30, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(waiter.get(30, TimeUnit.SECONDS)).isEqualTo("TESTER");
        }
    }

    @Test
    void aFailedTransactionReleasesTheLock(TransactionRunner runner, TestData data) {
        PlayerId player = data.player();

        try {
            runner.inPlayerTransaction(player, tx -> {
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expected) {
            // the lock must be gone now
        }

        Integer result = runner.inPlayerTransaction(player, tx -> 1);
        assertThat(result).isEqualTo(1);
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static int await(CyclicBarrier barrier) {
        try {
            return barrier.await(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("The other transaction never got inside", e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
