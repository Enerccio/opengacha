package org.opengacha.simulator;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.ItemId;
import org.opengacha.engine.PityState;
import org.opengacha.engine.Probabilities;
import org.opengacha.engine.RollResult;
import org.opengacha.engine.Transition;
import org.opengacha.engine.table.RateTable;

/**
 * The Markov chain of one rate table: every reachable (canonical) pity state, and for each, every
 * possible roll with its probability and the state it leads to.
 */
final class PityChain {

    private static final double TOLERANCE = 1e-13;
    private static final int MAX_ITERATIONS = 10_000_000;

    record Edge(int next, double probability, RollResult result) {}

    private final List<PityState> states = new ArrayList<>();
    private final List<Edge[]> edges = new ArrayList<>();
    private final StateSpace space;
    private final Map<PityState, Integer> index = new HashMap<>();
    // per state, the distinct next states with summed probability, for fast iteration
    private int[][] nextStates;
    private double[][] nextProbabilities;

    private final long maxStates;
    private final RateTable table;

    PityChain(RateTable table, @Nullable ItemId target, PityState start, long maxStates) {
        this.space = new StateSpace(table);
        this.maxStates = maxStates;
        this.table = table;
        StateBound.check(table, space, maxStates);
        Deque<Integer> pending = new ArrayDeque<>();
        pending.add(add(space.canonical(start)));
        add(space.canonical(PityState.EMPTY));
        pending.add(index.get(space.canonical(PityState.EMPTY)));
        while (!pending.isEmpty()) {
            int current = pending.poll();
            if (edges.get(current) != null) {
                continue;
            }
            List<Transition> transitions = Probabilities.transitions(table, states.get(current), target);
            Edge[] out = new Edge[transitions.size()];
            for (int i = 0; i < out.length; i++) {
                Transition transition = transitions.get(i);
                PityState next = space.canonical(transition.state());
                Integer nextIndex = index.get(next);
                if (nextIndex == null) {
                    nextIndex = add(next);
                    pending.add(nextIndex);
                }
                out[i] = new Edge(nextIndex, transition.probability().toDouble(), transition.result());
            }
            edges.set(current, out);
        }
        aggregate();
    }

    private int add(PityState state) {
        Integer existing = index.get(state);
        if (existing != null) {
            return existing;
        }
        if (states.size() >= maxStates) {
            throw new StateLimitException(StateBound.of(space, table), maxStates);
        }
        states.add(state);
        edges.add(null);
        index.put(state, states.size() - 1);
        return states.size() - 1;
    }

    private void aggregate() {
        nextStates = new int[states.size()][];
        nextProbabilities = new double[states.size()][];
        for (int s = 0; s < states.size(); s++) {
            Map<Integer, Double> summed = new LinkedHashMap<>();
            for (Edge edge : edges.get(s)) {
                summed.merge(edge.next(), edge.probability(), Double::sum);
            }
            nextStates[s] = summed.keySet().stream().mapToInt(Integer::intValue).toArray();
            nextProbabilities[s] = summed.values().stream().mapToDouble(Double::doubleValue).toArray();
        }
    }

    int size() {
        return states.size();
    }

    Edge[] edges(int state) {
        return edges.get(state);
    }

    int indexOf(PityState state) {
        Integer found = index.get(space.canonical(state));
        if (found == null) {
            throw new IllegalArgumentException("State not in the chain: " + state);
        }
        return found;
    }

    /**
     * The long-run share of pulls spent in each state. Power iteration on the lazy chain
     * {@code (I + P) / 2}, which has the same stationary distribution and can't oscillate.
     */
    double[] stationary() {
        int n = states.size();
        double[] current = new double[n];
        current[indexOf(PityState.EMPTY)] = 1;
        double[] next = new double[n];
        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            Arrays.fill(next, 0);
            for (int s = 0; s < n; s++) {
                double mass = current[s];
                if (mass == 0) {
                    continue;
                }
                next[s] += mass / 2;
                int[] to = nextStates[s];
                double[] p = nextProbabilities[s];
                for (int i = 0; i < to.length; i++) {
                    next[to[i]] += mass * p[i] / 2;
                }
            }
            double difference = 0;
            double total = 0;
            for (int s = 0; s < n; s++) {
                difference += Math.abs(next[s] - current[s]);
                total += next[s];
            }
            double[] swap = current;
            current = next;
            next = swap;
            for (int s = 0; s < n; s++) {
                current[s] /= total;
            }
            if (difference < TOLERANCE) {
                return current;
            }
        }
        throw new IllegalStateException("The stationary distribution did not converge");
    }

    /**
     * How many pulls from {@code start} until a roll satisfies {@code goal}.
     *
     * <p>The distribution is propagated with probabilities until almost no mass is left. The worst
     * case is found separately and exactly, by tracking which states can still be reached without
     * the goal: if that set becomes empty, the goal is certain by then; if it repeats, there is no
     * bound.
     */
    PullsToGoal pullsTo(Predicate<RollResult> goal, PityState start, int maxPulls) {
        int n = states.size();
        double[] current = new double[n];
        current[indexOf(start)] = 1;
        double[] next = new double[n];
        double expected = 0;
        double remaining = 1;
        List<Double> reached = new ArrayList<>(); // P(T <= pull), index = pull - 1
        boolean massDone = false;

        BitSet support = new BitSet(n);
        support.set(indexOf(start));
        Set<BitSet> seen = new HashSet<>();
        seen.add((BitSet) support.clone());
        Integer worstCase = null;
        boolean supportDone = false;

        for (int pull = 1; pull <= maxPulls && !(massDone && supportDone); pull++) {
            if (!massDone) {
                expected += remaining;
                Arrays.fill(next, 0);
                for (int s = 0; s < n; s++) {
                    double mass = current[s];
                    if (mass == 0) {
                        continue;
                    }
                    for (Edge edge : edges.get(s)) {
                        if (!goal.test(edge.result())) {
                            next[edge.next()] += mass * edge.probability();
                        }
                    }
                }
                remaining = 0;
                for (double mass : next) {
                    remaining += mass;
                }
                reached.add(1 - remaining);
                double[] swap = current;
                current = next;
                next = swap;
                if (remaining < 1e-12) {
                    expected += remaining;
                    massDone = true;
                }
            }
            if (!supportDone) {
                BitSet following = new BitSet(n);
                for (int s = support.nextSetBit(0); s >= 0; s = support.nextSetBit(s + 1)) {
                    for (Edge edge : edges.get(s)) {
                        if (!goal.test(edge.result())) {
                            following.set(edge.next());
                        }
                    }
                }
                support = following;
                if (support.isEmpty()) {
                    worstCase = pull;
                    supportDone = true;
                } else if (!seen.add((BitSet) support.clone())) {
                    supportDone = true; // the reachable set cycles: no bound
                }
            }
        }
        if (!massDone || !supportDone) {
            throw new IllegalStateException("The goal is not reached with near certainty within " + maxPulls + " pulls");
        }
        return PullsToGoal.of(expected, reached, worstCase);
    }
}
