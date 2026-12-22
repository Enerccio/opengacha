package org.opengacha.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Amount;

class DomainErrorTest {

    @Test
    void codesAreStable() {
        assertThat(new DomainError.NotFound("Player", "42").code()).isEqualTo("not_found");
        assertThat(new DomainError.Conflict("x").code()).isEqualTo("conflict");
        assertThat(insufficientFunds().code()).isEqualTo("insufficient_funds");
        assertThat(new DomainError.Validation("count", "x").code()).isEqualTo("validation_failed");
        assertThat(new DomainError.Forbidden("x").code()).isEqualTo("forbidden");
        assertThat(new DomainError.Restricted("a", "x").code()).isEqualTo("restricted_by_policy");
        assertThat(new DomainError.RateLimited(java.time.Duration.ofSeconds(5)).code()).isEqualTo("rate_limited");
        assertThat(new DomainError.Unauthenticated("x").code()).isEqualTo("unauthenticated");
    }

    @Test
    void messagesDescribeTheFailure() {
        assertThat(new DomainError.NotFound("Player", "42").message()).isEqualTo("Player not found: 42");
        assertThat(insufficientFunds().message()).isEqualTo("Not enough premium: need 160, have 100");
        assertThat(new DomainError.Validation("count", "must be 1 or 10").message()).isEqualTo("must be 1 or 10");
    }

    @Test
    void everyKindIsHandledExhaustively() {
        DomainError error = new DomainError.Forbidden("no");

        String kind = switch (error) {
            case DomainError.NotFound e -> "not found";
            case DomainError.Conflict e -> "conflict";
            case DomainError.InsufficientFunds e -> "funds";
            case DomainError.InDebt e -> "debt";
            case DomainError.Restricted e -> "restricted";
            case DomainError.AccountDisabled e -> "disabled";
            case DomainError.Unavailable e -> "unavailable";
            case DomainError.RateLimited e -> "limited";
            case DomainError.Validation e -> "validation";
            case DomainError.Forbidden e -> "forbidden";
            case DomainError.Unauthenticated e -> "unauthenticated";
        };

        assertThat(kind).isEqualTo("forbidden");
    }

    @Test
    void exceptionCarriesTheError() {
        DomainError error = new DomainError.NotFound("Player", "42");
        DomainException exception = new DomainException(error);

        assertThat(exception.error()).isSameAs(error);
        assertThat(exception).hasMessage("Player not found: 42");
        assertThatNullPointerException().isThrownBy(() -> new DomainException(nullError()));
    }

    private static DomainError.InsufficientFunds insufficientFunds() {
        return new DomainError.InsufficientFunds(new CurrencyId("premium"), new Amount(160), new Amount(100));
    }

    @SuppressWarnings("NullAway")
    private static DomainError nullError() {
        return null;
    }
}
