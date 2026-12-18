package org.opengacha.common.error;

import java.util.Objects;

/** Carries a {@link DomainError} out of domain code. Rolls back the surrounding transaction. */
public final class DomainException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient DomainError error;

    public DomainException(DomainError error) {
        super(Objects.requireNonNull(error, "error").message());
        this.error = error;
    }

    public DomainError error() {
        return error;
    }
}
