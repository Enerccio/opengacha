package org.opengacha.admin;

import static org.opengacha.persistence.jooq.Tables.PULL;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.common.id.CounterKey;
import org.opengacha.config.VersionRef;
import org.opengacha.engine.PityState;
import org.opengacha.engine.Probabilities;
import org.opengacha.engine.TierProbability;

/**
 * Compares what players pulled with the published odds. Every pull is compared with the odds it
 * had at that moment, given the player's pity, not with the long-run rate: a new banner, where
 * few have reached pity yet, would otherwise look wrong.
 */
public final class RateMonitor {

    /** Below this variance the deviation says nothing, since single lucky pulls dominate it. */
    private static final double MIN_VARIANCE = 10;
    private static final int MAX_CACHED = 50_000;

    /**
     * One rarity of a rate table version.
     *
     * @param hits pulls that gave the rarity
     * @param expected how many the odds predict
     * @param deviation the difference in standard deviations; 0 while there are too few pulls to
     *     tell, infinite if something happened that the odds rule out
     */
    public record Line(VersionRef table, int rarity, long pulls, long hits, double expected, double deviation) {}

    private record State(VersionRef table, String pity) {}

    private static final class Sum {
        long pulls;
        long hits;
        double expected;
        double variance;
        boolean impossible;
    }

    private final RateTableVersions versions;
    private final Map<State, Map<Integer, Double>> odds = new ConcurrentHashMap<>();

    public RateMonitor(RateTableVersions versions) {
        this.versions = versions;
    }

    /** Checks the main rolls made since a time. */
    public List<Line> check(DSLContext dsl, Instant since) {
        var count = DSL.count();
        Map<State, Map<Integer, Integer>> pulled = new HashMap<>();
        dsl.select(PULL.RATE_TABLE_ID, PULL.RATE_TABLE_VERSION, PULL.PITY_BEFORE, PULL.RARITY, count).from(PULL)
                .where(PULL.CREATED_AT.ge(OffsetDateTime.ofInstant(since, ZoneOffset.UTC)), PULL.ROLL_KIND.eq("MAIN"))
                .groupBy(PULL.RATE_TABLE_ID, PULL.RATE_TABLE_VERSION, PULL.PITY_BEFORE, PULL.RARITY)
                .forEach(row -> pulled.computeIfAbsent(new State(new VersionRef(row.value1(), row.value2()), row.value3()), key -> new HashMap<>())
                        .put(row.value4().intValue(), row.value5()));
        if (odds.size() > MAX_CACHED) {
            odds.clear();
        }
        Map<VersionRef, Map<Integer, Sum>> sums = new HashMap<>();
        pulled.forEach((state, hits) -> {
            long pulls = hits.values().stream().mapToLong(Integer::longValue).sum();
            Map<Integer, Double> tiers = odds.computeIfAbsent(state, key -> odds(dsl, key));
            Map<Integer, Sum> table = sums.computeIfAbsent(state.table(), key -> new TreeMap<>(Comparator.reverseOrder()));
            tiers.forEach((rarity, p) -> {
                int hit = hits.getOrDefault(rarity, 0);
                Sum sum = table.computeIfAbsent(rarity, key -> new Sum());
                sum.pulls += pulls;
                sum.hits += hit;
                sum.expected += pulls * p;
                sum.variance += pulls * p * (1 - p);
                sum.impossible |= p == 0 && hit > 0 || p == 1 && hit < pulls;
            });
        });
        List<Line> lines = new ArrayList<>();
        sums.forEach((table, tiers) -> tiers.forEach((rarity, sum) -> lines.add(new Line(table, rarity, sum.pulls, sum.hits, sum.expected,
                sum.impossible ? Double.POSITIVE_INFINITY : sum.variance < MIN_VARIANCE ? 0 : (sum.hits - sum.expected) / Math.sqrt(sum.variance)))));
        lines.sort(Comparator.comparing((Line line) -> line.table().toString()).thenComparing(Line::rarity, Comparator.reverseOrder()));
        return lines;
    }

    private Map<Integer, Double> odds(DSLContext dsl, State state) {
        Map<Integer, Double> tiers = new HashMap<>();
        for (TierProbability tier : Probabilities.current(versions.published(dsl, state.table()).table().table(), pity(state.pity()), null).tiers()) {
            tiers.put(tier.rarity(), tier.probability().toDouble());
        }
        return tiers;
    }

    /** Reads what the pull history stores: counters as key=value pairs, those at 0 left out. */
    static PityState pity(String text) {
        Map<CounterKey, Integer> values = new HashMap<>();
        for (String pair : text.isEmpty() ? new String[0] : text.split(",")) {
            int equals = pair.lastIndexOf('=');
            values.put(new CounterKey(pair.substring(0, equals)), Integer.parseInt(pair.substring(equals + 1)));
        }
        return new PityState(values);
    }
}
