package org.opengacha.common.value;

import java.math.BigInteger;
import java.util.Currency;
import java.util.Objects;

/**
 * A real-money price in minor units (cents) of an ISO 4217 currency. Used for store pack prices
 * and money estimates, never for in-game currency.
 */
public record Money(long minorUnits, Currency currency) {

    public Money {
        Objects.requireNonNull(currency, "currency");
        if (minorUnits < 0) {
            throw new IllegalArgumentException("Money must not be negative, got: " + minorUnits);
        }
    }

    public static Money of(long minorUnits, String currencyCode) {
        return new Money(minorUnits, Currency.getInstance(currencyCode));
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(minorUnits, other.minorUnits), currency);
    }

    public Money times(long factor) {
        if (factor < 0) {
            throw new IllegalArgumentException("Factor must not be negative, got: " + factor);
        }
        return new Money(Math.multiplyExact(minorUnits, factor), currency);
    }

    /**
     * This price multiplied by {@code numerator / denominator}, rounded half up to a whole minor
     * unit. For example the price of 160 gems when 60 gems cost 99 cents is
     * {@code Money.of(99, "EUR").scaled(160, 60)}.
     */
    public Money scaled(long numerator, long denominator) {
        if (numerator < 0) {
            throw new IllegalArgumentException("Numerator must not be negative, got: " + numerator);
        }
        if (denominator <= 0) {
            throw new IllegalArgumentException("Denominator must be positive, got: " + denominator);
        }
        BigInteger two = BigInteger.TWO;
        BigInteger den = BigInteger.valueOf(denominator);
        BigInteger product = BigInteger.valueOf(minorUnits).multiply(BigInteger.valueOf(numerator));
        BigInteger rounded = product.multiply(two).add(den).divide(den.multiply(two));
        return new Money(rounded.longValueExact(), currency);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException(
                    "Currency mismatch: " + currency.getCurrencyCode() + " vs " + other.currency.getCurrencyCode());
        }
    }

    @Override
    public String toString() {
        return minorUnits + " " + currency.getCurrencyCode() + " (minor units)";
    }
}
