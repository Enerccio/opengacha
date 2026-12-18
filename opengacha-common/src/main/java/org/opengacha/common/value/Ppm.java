package org.opengacha.common.value;

/**
 * A probability in integer parts per million: 0 is never, {@value #SCALE} is always. All rate math
 * uses this type; there is no floating point anywhere in the roll path.
 */
public record Ppm(int value) implements Comparable<Ppm> {

    public static final int SCALE = 1_000_000;
    public static final Ppm ZERO = new Ppm(0);
    public static final Ppm ONE = new Ppm(SCALE);

    public Ppm {
        if (value < 0 || value > SCALE) {
            throw new IllegalArgumentException("Ppm must be between 0 and " + SCALE + ", got: " + value);
        }
    }

    /** Sum of two probabilities. Fails if it would exceed certainty. */
    public Ppm plus(Ppm other) {
        long sum = (long) value + other.value;
        if (sum > SCALE) {
            throw new ArithmeticException("Ppm sum exceeds " + SCALE + ": " + value + " + " + other.value);
        }
        return new Ppm((int) sum);
    }

    /** Sum of two probabilities, capped at certainty. Used by pity curves. */
    public Ppm plusCapped(Ppm other) {
        return new Ppm((int) Math.min(SCALE, (long) value + other.value));
    }

    /** Difference of two probabilities. Fails if it would be negative. */
    public Ppm minus(Ppm other) {
        if (other.value > value) {
            throw new ArithmeticException("Ppm difference is negative: " + value + " - " + other.value);
        }
        return new Ppm(value - other.value);
    }

    /** The probability of the opposite outcome. */
    public Ppm complement() {
        return new Ppm(SCALE - value);
    }

    public boolean isZero() {
        return value == 0;
    }

    public boolean isCertain() {
        return value == SCALE;
    }

    @Override
    public int compareTo(Ppm other) {
        return Integer.compare(value, other.value);
    }

    @Override
    public String toString() {
        return value + "ppm";
    }
}
