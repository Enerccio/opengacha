/**
 * The pure gacha roll engine. {@link org.opengacha.engine.PullEngine#pull} takes a rate table, the
 * player's pity state and a random source, and returns what was rolled plus the new pity state. It
 * does no I/O and reads no clock, so the server, the simulator and the tests all run the same code.
 *
 * <p>{@link org.opengacha.engine.Probabilities} computes the exact probability of every item from
 * the same code path, so displayed odds and actual rolls can't disagree.
 */
@NullMarked
package org.opengacha.engine;

import org.jspecify.annotations.NullMarked;
