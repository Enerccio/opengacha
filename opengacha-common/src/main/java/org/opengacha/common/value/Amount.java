package org.opengacha.common.value;

/**
 * A non-negative quantity of a currency or item. Arithmetic is overflow-checked and never produces
 * a negative amount. Balances that may go negative (refund debt) are tracked as signed values, not
 * as an Amount.
 */
public record Amount(long value) implements Comparable<Amount> {

    public static final Amount ZERO = new Amount(0);

    public Amount {
        if (value < 0) {
            throw new IllegalArgumentException("Amount must not be negative, got: " + value);
        }
    }

    public Amount plus(Amount other) {
        return new Amount(Math.addExact(value, other.value));
    }

    /** Fails if {@code other} is larger than this amount. */
    public Amount minus(Amount other) {
        if (other.value > value) {
            throw new ArithmeticException("Amount would be negative: " + value + " - " + other.value);
        }
        return new Amount(value - other.value);
    }

    public Amount times(long factor) {
        if (factor < 0) {
            throw new IllegalArgumentException("Factor must not be negative, got: " + factor);
        }
        return new Amount(Math.multiplyExact(value, factor));
    }

    /** Applies a signed change. Fails if the result would be negative. */
    public Amount apply(Delta delta) {
        long result = Math.addExact(value, delta.value());
        if (result < 0) {
            throw new ArithmeticException("Amount would be negative: " + value + " + " + delta.value());
        }
        return new Amount(result);
    }

    public boolean isZero() {
        return value == 0;
    }

    public Amount min(Amount other) {
        return value <= other.value ? this : other;
    }

    @Override
    public int compareTo(Amount other) {
        return Long.compare(value, other.value);
    }

    @Override
    public String toString() {
        return Long.toString(value);
    }
}
