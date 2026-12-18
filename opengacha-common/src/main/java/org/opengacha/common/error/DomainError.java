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
