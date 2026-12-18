package org.opengacha.testing;

import org.opengacha.common.random.RandomSource;
import org.opengacha.common.random.SeededRandomSource;

/**
 * Reproducible pseudo-randomness for tests: the same seed always produces the same sequence. The
 * same generator as {@link SeededRandomSource}, which the simulator uses.
 *
 * <p>Not thread-safe; give each thread its own instance.
 */
public final class SeededRandom implements RandomSource {

    private final SeededRandomSource delegate;

    public SeededRandom(long seed) {
        this.delegate = new SeededRandomSource(seed);
    }

    @Override
    public int nextInt(int bound) {
        return delegate.nextInt(bound);
    }

    @Override
    public long nextLong() {
        return delegate.nextLong();
    }
}
