package org.opengacha.engine.table;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.opengacha.common.value.Ppm;

/**
 * How a tier's rate grows with the number of pulls since that tier was last hit (soft pity). Hard
 * pity is separate: see {@link PityRule#hard()}.
 *
 * <p>Pull numbers count from 1: the first pull after a hit is pull 1.
 */
public sealed interface PityCurve {

    /** The tier's rate on pull number {@code pullNumber}, before capping at certainty. */
    Ppm rate(Ppm base, int pullNumber);

    /** No soft pity: the rate stays at the base rate. */
    record None() implements PityCurve {

        @Override
        public Ppm rate(Ppm base, int pullNumber) {
            return base;
        }
    }

    /**
     * From pull {@code start} on, every pull adds {@code step} to the rate. With base 0.6 %, start
     * 74 and step 6 %, pull 74 has 6.6 %, pull 75 has 12.6 %, and so on.
     */
    record Linear(int start, Ppm step) implements PityCurve {

        public Linear {
            Objects.requireNonNull(step, "step");
            if (start < 1) {
                throw new IllegalArgumentException("Soft pity must start at pull 1 or later, got: " + start);
            }
            if (step.isZero()) {
                throw new IllegalArgumentException("Soft pity step must be above 0");
            }
        }

        @Override
        public Ppm rate(Ppm base, int pullNumber) {
            if (pullNumber < start) {
                return base;
            }
            long boost = (long) step.value() * (pullNumber - start + 1);
            return base.plusCapped(new Ppm((int) Math.min(boost, Ppm.SCALE)));
        }
    }

    /**
     * Explicit rates by pull number, for any curve. A pull uses the entry with the highest pull
     * number at or below it; before the first entry, the base rate applies.
     */
    record Table(SortedMap<Integer, Ppm> rates) implements PityCurve {

        public Table {
            if (rates.isEmpty()) {
                throw new IllegalArgumentException("A pity table needs at least one entry");
            }
            if (rates.firstKey() < 1) {
                throw new IllegalArgumentException("Pity table pull numbers start at 1, got: " + rates.firstKey());
            }
            rates = Collections.unmodifiableSortedMap(new TreeMap<>(rates));
        }

        public static Table of(Map<Integer, Ppm> rates) {
            return new Table(new TreeMap<>(rates));
        }

        @Override
        public Ppm rate(Ppm base, int pullNumber) {
            SortedMap<Integer, Ppm> upTo = rates.headMap(pullNumber + 1);
            return upTo.isEmpty() ? base : upTo.get(upTo.lastKey());
        }
    }
}
