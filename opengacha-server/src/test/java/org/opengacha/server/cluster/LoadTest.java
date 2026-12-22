package org.opengacha.server.cluster;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.opengacha.server.cluster.Cluster.Player;
import org.opengacha.server.cluster.Cluster.Response;

/**
 * Measures throughput and latency. Not part of the build, since the numbers depend on the machine:
 *
 * <pre>./mvnw -pl opengacha-server -am test -Dtest=LoadTest -Dsurefire.failIfNoSpecifiedTests=false -Dload.players=64</pre>
 */
@EnabledIfSystemProperty(named = "load.players", matches = "\\d+")
class LoadTest {

    private static final Duration LENGTH = Duration.ofSeconds(Long.getLong("load.seconds", 6));

    private interface Step {
        /** @return the response, or null when this player has nothing left to do */
        @org.jspecify.annotations.Nullable Response run(Player player, int index, int round) throws Exception;
    }

    @Test
    void measure() throws Exception {
        int count = Integer.getInteger("load.players");
        int size = Integer.getInteger("load.servers", 1);
        try (Cluster cluster = new Cluster(size, 0)) {
            List<Player> players = new ArrayList<>();
            sql(cluster, "create extension if not exists pg_stat_statements");
            for (int i = 0; i < count; i++) {
                players.add(cluster.player("load-" + i, 10_000_000));
            }
            System.out.printf("%n%d server(s), %d players at once, each sends its next request when it has the answer%n", size, count);
            System.out.printf("%-22s %10s %8s %8s %8s %8s %8s%n", "", "requests/s", "p50 ms", "p95 ms", "p99 ms", "failed", "SQL");
            measure(cluster, "(warm-up)", players, (p, i, n) -> cluster.server(i % size).send("POST", "/gacha/pull", p.token(), Cluster.pull(1, "warm-" + n)));
            measure(cluster, "wallet", players, (p, i, n) -> cluster.server(i % size).send("GET", "/me/wallet", p.token(), null));
            measure(cluster, "banners", players, (p, i, n) -> cluster.server(i % size).send("GET", "/banners", p.token(), null));
            measure(cluster, "single pull", players, (p, i, n) -> cluster.server(i % size).send("POST", "/gacha/pull", p.token(), Cluster.pull(1, "one-" + n)));
            measure(cluster, "ten-pull", players, (p, i, n) -> cluster.server(i % size).send("POST", "/gacha/pull", p.token(), Cluster.pull(10, "ten-" + n)));
            measure(cluster, "shop purchase", players, (p, i, n) -> cluster.server(i % size).send("POST", "/shops/store/buy", p.token(), Cluster.buy("buy-" + n)));
            measure(cluster, "mail claim", players, (p, i, n) -> n >= Cluster.CAMPAIGNS ? null
                    : cluster.server(i % size).send("POST", "/me/mail/mail-" + n + "/claim", p.token(), null));
        }
    }

    private static void measure(Cluster cluster, String name, List<Player> players, Step step) throws Exception {
        ConcurrentLinkedQueue<Long> times = new ConcurrentLinkedQueue<>();
        AtomicLong failed = new AtomicLong();
        sql(cluster, "select pg_stat_statements_reset()");
        long start = System.nanoTime();
        long until = start + LENGTH.toNanos();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> work = new ArrayList<>();
            for (int i = 0; i < players.size(); i++) {
                int index = i;
                work.add(pool.submit(() -> {
                    for (int round = 0; System.nanoTime() < until; round++) {
                        long sent = System.nanoTime();
                        Response response = step.run(players.get(index), index, round);
                        if (response == null) {
                            break;
                        }
                        times.add(System.nanoTime() - sent);
                        if (response.status() != 200 && failed.incrementAndGet() == 1) {
                            System.out.println("first failure: " + response);
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> each : work) {
                each.get();
            }
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        long[] sorted = times.stream().mapToLong(Long::longValue).sorted().toArray();
        System.out.printf(Locale.ROOT, "%-22s %10.0f %8.1f %8.1f %8.1f %8d %8.1f%n", name, sorted.length / seconds, at(sorted, 0.5), at(sorted, 0.95),
                at(sorted, 0.99), failed.get(), Double.parseDouble(sql(cluster, "select coalesce(sum(calls), 0) from pg_stat_statements")) / sorted.length);
        if (Boolean.getBoolean("load.statements")) {
            System.out.println(sql(cluster, "select string_agg(line, E'\\n') from (select format('%8s x %7s ms  %s', round(calls::numeric / " + sorted.length
                    + ", 1), round(mean_exec_time::numeric, 3), left(regexp_replace(query, '\\s+', ' ', 'g'), 150)) as line"
                    + " from pg_stat_statements where calls > " + sorted.length / 2 + " order by calls desc limit 45) top"));
        }
    }

    /** Runs a statement and returns its first value; the SQL column says how many statements a request takes. */
    private static String sql(Cluster cluster, String statement) throws java.sql.SQLException {
        try (var connection = java.sql.DriverManager.getConnection(cluster.jdbcUrl(), cluster.postgres().getUsername(), cluster.postgres().getPassword());
                var query = connection.createStatement()) {
            if (!query.execute(statement)) {
                return "";
            }
            var result = query.getResultSet();
            return result.next() ? String.valueOf(result.getString(1)) : "";
        }
    }

    private static double at(long[] sorted, double quantile) {
        return sorted[(int) Math.min(sorted.length - 1, Math.floor(sorted.length * quantile))] / 1e6;
    }
}
