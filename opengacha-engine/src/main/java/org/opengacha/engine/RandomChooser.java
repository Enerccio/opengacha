package org.opengacha.engine;

import org.opengacha.common.random.RandomSource;

/**
 * Draws each choice from a random source. A choice with a single candidate takes no draw; any
 * other takes one {@code nextInt(total weight)}, mapped onto the options in listed order.
 */
final class RandomChooser implements Chooser {

    private final RandomSource random;

    RandomChooser(RandomSource random) {
        this.random = random;
    }

    @Override
    public int choose(int[] weights) {
        long total = 0;
        int candidates = 0;
        int only = -1;
        for (int i = 0; i < weights.length; i++) {
            if (weights[i] > 0) {
                total += weights[i];
                candidates++;
                only = i;
            }
        }
        if (candidates == 0) {
            throw new IllegalStateException("Nothing to choose from");
        }
        if (candidates == 1) {
            return only;
        }
        int draw = random.nextInt(Math.toIntExact(total));
        for (int i = 0; i < weights.length; i++) {
            if (draw < weights[i]) {
                return i;
            }
            draw -= weights[i];
        }
        throw new AssertionError("Draw out of range");
    }
}
