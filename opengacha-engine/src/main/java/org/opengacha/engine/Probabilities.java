package org.opengacha.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;

/**
 * Exact odds of the next pull. Computed by walking every possible choice through the same code
 * {@link PullEngine} uses for a random pull, so the two can't disagree.
 */
public final class Probabilities {

    private Probabilities() {}

    /** The odds of a pull with all counters at 0: no pity, no guarantee due. */
    public static ProbabilityTable base(RateTable table) {
        return current(table, PityState.EMPTY, null);
    }

    /** The odds of the next pull for a player with this pity state and target. */
    public static ProbabilityTable current(RateTable table, PityState state, @Nullable ItemId target) {
        Map<Integer, Fraction> tiers = new LinkedHashMap<>();
        for (Tier tier : table.tiers()) {
            tiers.put(tier.rarity(), Fraction.ZERO);
        }
        Map<String, Row> rows = new LinkedHashMap<>();
        for (Transition transition : transitions(table, state, target)) {
            RollResult result = transition.result();
            tiers.merge(result.rarity(), transition.probability(), Fraction::plus);
            rows.computeIfAbsent(result.rarity() + "/" + result.item(), key -> new Row(result))
                    .add(result, transition.probability());
        }

        List<TierProbability> tierList = tiers.entrySet().stream()
                .map(entry -> new TierProbability(entry.getKey(), entry.getValue()))
                .toList();
        List<ItemProbability> items = rows.values().stream()
                .map(Row::toItemProbability)
                .sorted(Comparator.comparingInt(ItemProbability::rarity).reversed()
                        .thenComparing(ItemProbability::probability, Comparator.reverseOrder())
                        .thenComparing(row -> row.item().value()))
                .toList();
        return new ProbabilityTable(tierList, items);
    }

    /**
     * Every possible outcome of the next pull, one per distinct path of choices, with the state
     * after it. The probabilities add up to exactly 1. Used for the odds table and by the simulator's
     * Markov chain.
     */
    public static List<Transition> transitions(RateTable table, PityState state, @Nullable ItemId target) {
        PullEngine.requireTargetable(table, target);
        List<Transition> transitions = new ArrayList<>();
        Deque<int[]> pending = new ArrayDeque<>();
        pending.push(new int[0]);
        while (!pending.isEmpty()) {
            int[] prefix = pending.pop();
            PathChooser chooser = new PathChooser(prefix);
            PullOutcome outcome = Roller.roll(table, state, target, chooser);
            transitions.add(new Transition(outcome.result(), outcome.state(), chooser.probability()));

            // Every alternative not yet taken at a choice made after the prefix is a new path.
            for (int point = prefix.length; point < chooser.points(); point++) {
                int[] weights = chooser.weights(point);
                for (int option = chooser.chosen(point) + 1; option < weights.length; option++) {
                    if (weights[option] > 0) {
                        pending.push(chooser.prefixWith(point, option));
                    }
                }
            }
        }
        return List.copyOf(transitions);
    }

    private static final class Row {
        private final ItemId item;
        private final CategoryId category;
        private final int rarity;
        private boolean featured;
        private final TreeSet<String> sources = new TreeSet<>(
                Comparator.comparing((String source) -> !source.equals(RollResult.FEATURED))
                        .thenComparing(Comparator.naturalOrder()));
        private Fraction probability = Fraction.ZERO;

        Row(RollResult result) {
            this.item = result.item();
            this.category = result.category();
            this.rarity = result.rarity();
        }

        void add(RollResult result, Fraction pathProbability) {
            featured |= result.featured();
            sources.add(result.pool() == null ? RollResult.FEATURED : result.pool().value());
            probability = probability.plus(pathProbability);
        }

        ItemProbability toItemProbability() {
            return new ItemProbability(item, category, rarity, featured, new ArrayList<>(sources), probability);
        }
    }

    /** Follows a fixed prefix of choices, then takes the first candidate of every new choice. */
    private static final class PathChooser implements Chooser {
        private final int[] prefix;
        private final List<int[]> weights = new ArrayList<>();
        private final List<Integer> chosen = new ArrayList<>();

        PathChooser(int[] prefix) {
            this.prefix = prefix;
        }

        @Override
        public int choose(int[] options) {
            int point = chosen.size();
            int index;
            if (point < prefix.length) {
                index = prefix[point];
            } else {
                index = 0;
                while (options[index] == 0) {
                    index++;
                }
            }
            weights.add(options.clone());
            chosen.add(index);
            return index;
        }

        int points() {
            return chosen.size();
        }

        int[] weights(int point) {
            return weights.get(point);
        }

        int chosen(int point) {
            return chosen.get(point);
        }

        int[] prefixWith(int point, int option) {
            int[] path = new int[point + 1];
            for (int i = 0; i < point; i++) {
                path[i] = chosen.get(i);
            }
            path[point] = option;
            return path;
        }

        Fraction probability() {
            Fraction probability = Fraction.ONE;
            for (int point = 0; point < chosen.size(); point++) {
                long total = 0;
                for (int weight : weights.get(point)) {
                    total += weight;
                }
                probability = probability.times(Fraction.of(weights.get(point)[chosen.get(point)], total));
            }
            return probability;
        }
    }
}
