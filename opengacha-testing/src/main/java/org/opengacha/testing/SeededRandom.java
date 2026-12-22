package org.opengacha.testing;

import org.opengacha.common.random.RandomSource;
import org.opengacha.common.random.SeededRandomSource;

/**
 * Reproducible pseudo-randomness for tests: the same seed always produces the same sequence. The
 * same generator as {@link SeededRandomSource}, which the simulator uses.
 *
 * <p>Safe to share between threads, as the server's own source is: IDs drawn from it stay unique. Which
 * thread gets which number is then up to chance.
 */
public final class SeededRandom implements RandomSource {

    private final SeededRandomSource delegate;

    public SeededRandom(long seed) {
        this.delegate = new SeededRandomSource(seed);
    }

    @Override
    public synchronized int nextInt(int bound) {
        return delegate.nextInt(bound);
    }

    @Override
    public synchronized long nextLong() {
        return delegate.nextLong();
    }
}
