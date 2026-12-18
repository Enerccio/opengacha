package org.opengacha.common.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class AmountTest {

    @Test
    void mustNotBeNegative() {
        assertThat(new Amount(0)).isEqualTo(Amount.ZERO);
        assertThatIllegalArgumentException().isThrownBy(() -> new Amount(-1));
    }

    @Test
    void plusAndTimesAreOverflowChecked() {
        assertThat(new Amount(160).plus(new Amount(1_440))).isEqualTo(new Amount(1_600));
        assertThat(new Amount(160).times(10)).isEqualTo(new Amount(1_600));
        assertThat(new Amount(160).times(0)).isEqualTo(Amount.ZERO);
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> new Amount(Long.MAX_VALUE).plus(new Amount(1)));
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> new Amount(Long.MAX_VALUE).times(2));
        assertThatIllegalArgumentException().isThrownBy(() -> new Amount(1).times(-1));
    }

    @Test
    void minusNeverGoesNegative() {
        assertThat(new Amount(1_600).minus(new Amount(1_600))).isEqualTo(Amount.ZERO);
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> new Amount(159).minus(new Amount(160)));
    }

    @Test
    void appliesDeltas() {
        Amount balance = new Amount(300);

        assertThat(balance.apply(Delta.credit(new Amount(60)))).isEqualTo(new Amount(360));
        assertThat(balance.apply(Delta.debit(new Amount(300)))).isEqualTo(Amount.ZERO);
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> balance.apply(Delta.debit(new Amount(301))));
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> new Amount(Long.MAX_VALUE).apply(new Delta(1)));
    }

    @Test
    void orderingAndHelpers() {
        assertThat(new Amount(1)).isLessThan(new Amount(2));
        assertThat(new Amount(5).min(new Amount(3))).isEqualTo(new Amount(3));
        assertThat(new Amount(3).min(new Amount(5))).isEqualTo(new Amount(3));
        assertThat(Amount.ZERO.isZero()).isTrue();
        assertThat(new Amount(42).toString()).isEqualTo("42");
    }

    @Test
    void deltaDirections() {
        Delta credit = Delta.credit(new Amount(10));
        Delta debit = Delta.debit(new Amount(10));

        assertThat(credit.isCredit()).isTrue();
        assertThat(debit.isDebit()).isTrue();
        assertThat(Delta.ZERO.isCredit()).isFalse();
        assertThat(Delta.ZERO.isDebit()).isFalse();
        assertThat(credit.negate()).isEqualTo(debit);
        assertThat(credit.plus(debit)).isEqualTo(Delta.ZERO);
        assertThat(debit.magnitude()).isEqualTo(new Amount(10));
        assertThat(credit.toString()).isEqualTo("+10");
        assertThat(debit.toString()).isEqualTo("-10");
    }

    @Test
    void deltaArithmeticIsOverflowChecked() {
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> new Delta(Long.MAX_VALUE).plus(new Delta(1)));
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> new Delta(Long.MIN_VALUE).negate());
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> new Delta(Long.MIN_VALUE).magnitude());
    }
}
