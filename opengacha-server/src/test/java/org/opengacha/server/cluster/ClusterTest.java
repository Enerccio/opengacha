package org.opengacha.server.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.opengacha.persistence.jooq.Tables.PULL;
import static org.opengacha.persistence.jooq.Tables.SHOP_PURCHASE;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.cluster.Cluster.Player;
import org.opengacha.server.cluster.Cluster.Response;
import org.opengacha.wallet.Reconciliation;
import org.postgresql.ds.PGSimpleDataSource;
import tools.jackson.databind.JsonNode;

/** Two servers on one database, and one of them is killed while it works. */
class ClusterTest {

    private static final int PLAYERS = 16;
    private static final int ROUNDS = 30;
    private static final int FUNDS = 1000;
    private static final int LIMIT = 300;

    @Test
    void nothingIsLostOrDoneTwiceWhenAServerDies() throws Exception {
        try (Cluster cluster = new Cluster(2, LIMIT)) {
            aLimitCountsOnAllServersTogether(cluster);

            List<Player> players = new ArrayList<>();
            for (int i = 0; i < PLAYERS; i++) {
                players.add(cluster.player("player-" + i, FUNDS));
            }
            AtomicInteger done = new AtomicInteger();
            AtomicInteger lost = new AtomicInteger();
            Map<String, String> answers = new ConcurrentHashMap<>();
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> work = new ArrayList<>();
                for (Player player : players) {
                    work.add(pool.submit(() -> {
                        for (int round = 0; round < ROUNDS; round++) {
                            String key = "round-" + round;
                            int first = (round + players.indexOf(player)) % 2;
                            answers.put(player.id() + "/pull/" + key,
                                    retrying(cluster, first, "/gacha/pull", player, Cluster.pull(10, key), lost));
                            answers.put(player.id() + "/buy/" + key,
                                    retrying(cluster, first, "/shops/store/buy", player, Cluster.buy("buy-" + key), lost));
                            done.incrementAndGet();
                        }
                        return null;
                    }));
                }
                await("some work", () -> done.get() >= PLAYERS * ROUNDS / 3 || work.stream().anyMatch(each -> each.state() == Future.State.FAILED));
                for (Future<?> each : work) {
                    if (each.state() == Future.State.FAILED) {
                        each.get(); // says why
                    }
                }
                cluster.server(1).process.destroyForcibly().onExit().join(); // kill -9
                assertThat(done.get()).as("still in the middle of it").isLessThan(PLAYERS * ROUNDS);
                for (Future<?> each : work) {
                    each.get();
                }
            }
            assertThat(lost.get()).as("requests the dead server never answered").isPositive();

            // every request counted once, whoever answered, and a late retry still gets the first answer
            for (Player player : players) {
                Map<String, Long> balances = new HashMap<>();
                cluster.server(0).ok("GET", "/admin/players/" + player.id(), Cluster.ALICE, null).get("balances")
                        .forEach(balance -> balances.put(balance.get("currency").asString(), balance.get("amount").asLong()));
                assertThat(balances).containsEntry("gem", (long) FUNDS - ROUNDS * 10).containsEntry("coin", (long) FUNDS - ROUNDS)
                        .containsEntry("ticket", (long) ROUNDS);
                assertThat(cluster.server(0).send("POST", "/gacha/pull", player.token(), Cluster.pull(10, "round-3")).raw())
                        .isEqualTo(answers.get(player.id() + "/pull/round-3"));
            }
            PGSimpleDataSource database = new PGSimpleDataSource();
            database.setUrl(cluster.jdbcUrl());
            database.setUser(cluster.postgres().getUsername());
            database.setPassword(cluster.postgres().getPassword());
            TransactionRunner runner = new TransactionRunner(database);
            assertThat(runner.inTransaction(dsl -> dsl.fetchCount(PULL)).intValue()).isEqualTo(PLAYERS * ROUNDS * 10);
            assertThat(runner.inTransaction(dsl -> dsl.fetchCount(SHOP_PURCHASE)).intValue()).isEqualTo(PLAYERS * ROUNDS);
            List<Reconciliation.Mismatch> mismatches = runner.inTransaction(new Reconciliation(Clock.systemUTC())::check);
            assertThat(mismatches).isEmpty();

            // the other server takes over delivering events: all of them arrive, in order
            await("every event", () -> firstDeliveries(cluster.events, "pulls_made").size() == PLAYERS * ROUNDS
                    && firstDeliveries(cluster.events, "shop_purchase_made").size() == PLAYERS * ROUNDS);
            List<JsonNode> all = firstDeliveries(cluster.events, null);
            assertThat(all).extracting(event -> event.get("position").asLong()).isSorted();
            assertThat(cluster.server(0).send("GET", "/actuator/prometheus", null, null).status()).isEqualTo(401);
            assertThat(cluster.server(0).send("GET", "/actuator/prometheus", Cluster.ALICE, null).raw())
                    .contains("opengacha_events_total{type=\"pulls_made\"}", "opengacha_overdue{work=\"refunds\"} 0.0", "opengacha_reconciliation_mismatches 0.0");
            assertThat(Files.readString(cluster.server(0).log)).doesNotContain(" ERROR ");
        }
    }

    private static void aLimitCountsOnAllServersTogether(Cluster cluster) throws Exception {
        Player player = cluster.player("busy", 1);
        int allowed = 0;
        for (int i = 0; i < LIMIT + 20; i++) {
            Response response = cluster.server(i % 2).send("GET", "/me/pity", player.token(), null);
            if (response.status() == 200) {
                allowed++;
            } else {
                assertThat(response.status()).as(response.raw()).isEqualTo(429);
                assertThat(response.body().get("code").asString()).isEqualTo("rate_limited");
            }
        }
        assertThat(allowed).isEqualTo(LIMIT);
    }

    /** What a client does: when there is no answer, it asks the other server, with the same key. */
    private static String retrying(Cluster cluster, int first, String path, Player player, String body, AtomicInteger lost) throws Exception {
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                Response response = cluster.server((first + attempt) % 2).send("POST", path, player.token(), body);
                assertThat(response.status()).as(response.raw()).isEqualTo(200);
                return response.raw();
            } catch (IOException e) {
                lost.incrementAndGet();
                Thread.sleep(20);
            }
        }
        throw new AssertionError("no server answers");
    }

    /** Events may come more than once; the first time counts. */
    private static List<JsonNode> firstDeliveries(List<JsonNode> events, @org.jspecify.annotations.Nullable String type) {
        Map<Long, JsonNode> byId = new java.util.LinkedHashMap<>();
        for (JsonNode event : events) {
            if (type == null || event.get("type").asString().equals(type)) {
                byId.putIfAbsent(event.get("id").asLong(), event);
            }
        }
        return List.copyOf(byId.values());
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("waiting for " + what).isLessThan(until);
            Thread.sleep(20);
        }
    }
}
