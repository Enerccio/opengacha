package org.opengacha.engine;

/**
 * Makes each weighted choice of a roll. {@link RandomChooser} draws from a random source;
 * {@link Probabilities} walks every possible choice instead, through the same roll code.
 */
interface Chooser {

    /**
     * Picks an index. Options with weight 0 are never picked; at least one weight is positive.
     */
    int choose(int[] weights);
}
