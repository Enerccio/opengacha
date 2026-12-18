package org.opengacha.common.random;

import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * Reproducible pseudo-randomness: the same seed always produces the same sequence. For the
 * simulator and tests, never for production rolls.
 *
 * <p>Not thread-safe; give each thread its own instance.
 */
public final class SeededRandomSource implements RandomSource {

    private static final String ALGORITHM = "L64X128MixRandom";

    private final RandomGenerator generator;

    public SeededRandomSource(long seed) {
        this.generator = RandomGeneratorFactory.of(ALGORITHM).create(seed);
    }

    /**
     * A seed for stream {@code index} derived from a base seed, so that parallel workers get
     * independent, reproducible sequences whatever order they run in.
     */
    public static long derive(long seed, long index) {
        long z = seed + (index + 1) * 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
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
