package org.opengacha.common.value;

/** A signed change to a balance, as recorded in a ledger entry. */
public record Delta(long value) {

    public static final Delta ZERO = new Delta(0);

    public static Delta credit(Amount amount) {
        return new Delta(amount.value());
    }

    public static Delta debit(Amount amount) {
        return new Delta(-amount.value());
    }

    public Delta plus(Delta other) {
        return new Delta(Math.addExact(value, other.value));
    }

    public Delta negate() {
        return new Delta(Math.negateExact(value));
    }

    public boolean isCredit() {
        return value > 0;
    }

    public boolean isDebit() {
        return value < 0;
    }

    /** The size of the change, without its direction. */
    public Amount magnitude() {
        return new Amount(Math.absExact(value));
    }

    @Override
    public String toString() {
        return value > 0 ? "+" + value : Long.toString(value);
    }
}
