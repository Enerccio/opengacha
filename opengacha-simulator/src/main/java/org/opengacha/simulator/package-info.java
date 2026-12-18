/**
 * Effective rates for rate tables and reward rules.
 *
 * <ul>
 *   <li>{@link org.opengacha.simulator.ExactAnalysis}: a Markov chain over the pity counters,
 *       built from the engine's exact per-pull odds. Long-run rates, featured shares, expected
 *       rewards per pull, and the distribution of pulls needed to reach a goal.
 *   <li>{@link org.opengacha.simulator.MonteCarlo}: many simulated players running the real
 *       engine, rules and secondary rolls, to cross-check the exact figures.
 * </ul>
 */
@NullMarked
package org.opengacha.simulator;

import org.jspecify.annotations.NullMarked;
