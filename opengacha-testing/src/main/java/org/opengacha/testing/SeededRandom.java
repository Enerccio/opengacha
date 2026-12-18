package org.opengacha.testing;

import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import org.opengacha.common.random.RandomSource;

/**
 * Reproducible pseudo-randomness: the same seed always produces the same sequence. For
 * simulations and statistical tests, never for production rolls.
 *
 * <p>Not thread-safe; give each thread its own instance.
 */
public final class SeededRandom implements RandomSource {

    private static final String ALGORITHM = "L64X128MixRandom";

    private final RandomGenerator generator;

    public SeededRandom(long seed) {
        this.generator = RandomGeneratorFactory.of(ALGORITHM).create(seed);
    }

    @Override
    public int nextInt(int bound) {
        if (bound <= 0) {
            throw new IllegalArgumentException("Bound must be positive, got: " + bound);
        }
        return generator.nextInt(bound);
    }

    @Override
    public long nextLong() {
        return generator.nextLong();
    }
}
