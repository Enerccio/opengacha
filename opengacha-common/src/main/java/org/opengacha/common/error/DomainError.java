package org.opengacha.common.error;

import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Amount;

/**
 * An expected, business-level failure. Each kind has a stable {@link #code()} that API clients can
 * rely on; {@link #message()} is for humans and may change.
 */
public sealed interface DomainError {

    String code();

    String message();

    /** The requested thing does not exist. */
    record NotFound(String entity, String id) implements DomainError {
        @Override
        public String code() {
            return "not_found";
        }

        @Override
        public String message() {
            return entity + " not found: " + id;
        }
    }

    /** The request conflicts with the current state, e.g. a reused idempotency key. */
    record Conflict(String message) implements DomainError {
        @Override
        public String code() {
            return "conflict";
        }
    }

    /** The player cannot afford the cost. */
    record InsufficientFunds(CurrencyId currency, Amount required, Amount available) implements DomainError {
        @Override
        public String code() {
            return "insufficient_funds";
        }

        @Override
        public String message() {
            return "Not enough " + currency + ": need " + required + ", have " + available;
        }
    }

    /** A debt left by a refund blocks this until it is covered. */
    record InDebt(CurrencyId currency, Amount owed) implements DomainError {
        @Override
        public String code() {
            return "in_debt";
        }

        @Override
        public String message() {
            return "Blocked until a debt of " + owed + " " + currency + " from a refund is covered";
        }
    }

    /**
     * The rules of the player's jurisdiction, or the player's own choice, don't allow this.
     *
     * @param rule what is not allowed, such as {@code paid_random_rewards}
     */
    record Restricted(String rule, String message) implements DomainError {
        @Override
        public String code() {
            return "restricted_by_policy";
        }
    }

    /** The account is disabled; only an admin can enable it again. */
    record AccountDisabled() implements DomainError {
        @Override
        public String code() {
            return "account_disabled";
        }

        @Override
        public String message() {
            return "This account is disabled; contact support";
        }
    }

    /** Too many attempts; wait before trying again. */
    record RateLimited(java.time.Duration retryAfter) implements DomainError {
        @Override
        public String code() {
            return "rate_limited";
        }

        @Override
        public String message() {
            return "Too many attempts; try again in " + retryAfter.toSeconds() + " seconds";
        }
    }

    /** A service this depends on, such as a platform store, cannot be reached now. Retry later. */
    record Unavailable(String message) implements DomainError {
        @Override
        public String code() {
            return "unavailable";
        }
    }

    /** The request itself is invalid. */
    record Validation(String field, String message) implements DomainError {
        @Override
        public String code() {
            return "validation_failed";
        }
    }

    /** The caller has not proven who they are: no session, an expired one, or a rejected login. */
    record Unauthenticated(String message) implements DomainError {
        @Override
        public String code() {
            return "unauthenticated";
        }
    }

    /** The caller is not allowed to do this. */
    record Forbidden(String message) implements DomainError {
        @Override
        public String code() {
            return "forbidden";
        }
    }
}
