package org.opengacha.common.random;

/**
 * Source of random numbers for rolls and IDs. Production uses {@link SecureRandomSource}; tests
 * and the simulator supply scripted or seeded implementations.
 */
public interface RandomSource {

    /** A uniformly distributed value in {@code [0, bound)}. {@code bound} must be positive. */
    int nextInt(int bound);

    /** A uniformly distributed 64-bit value. */
    long nextLong();
}
