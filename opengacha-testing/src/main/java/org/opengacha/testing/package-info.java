/**
 * Test support shared by all modules.
 *
 * <ul>
 *   <li>{@link org.opengacha.testing.PersistenceTest}: annotate a test class to get a migrated
 *       Postgres, reset before every test, with no Spring context.
 *   <li>{@link org.opengacha.testing.TestData}: creates regions and players.
 *   <li>{@link org.opengacha.testing.MutableClock}: a clock the test controls.
 *   <li>{@link org.opengacha.testing.ScriptedRandom} and
 *       {@link org.opengacha.testing.SeededRandom}: deterministic randomness.
 * </ul>
 */
@NullMarked
package org.opengacha.testing;

import org.jspecify.annotations.NullMarked;
