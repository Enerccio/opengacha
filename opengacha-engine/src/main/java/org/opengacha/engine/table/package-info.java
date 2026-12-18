/**
 * The rate table model: tiers, pity rules, distributions and pools. A {@link
 * org.opengacha.engine.table.RateTable} is immutable and checked when it is built, so the engine
 * never runs on an impossible table.
 *
 * <p>Records check their own values (non-empty lists, positive weights). {@code RateTable} checks
 * everything that spans several parts, and names the tier, branch or pool at fault.
 */
@NullMarked
package org.opengacha.engine.table;

import org.jspecify.annotations.NullMarked;
