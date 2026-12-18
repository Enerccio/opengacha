package org.opengacha.account;

import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;

/**
 * Trusts any credential as the subject: for local development and tests only. Anyone can log in
 * as anyone with it, so it must never be enabled in production.
 */
public final class DevIdentityVerifier implements IdentityVerifier {

    public static final String PROVIDER = "dev";

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public String verify(String credential) {
        if (credential == null || credential.isBlank() || credential.length() > 255) {
            throw new DomainException(new DomainError.Unauthenticated("The dev credential must be 1 to 255 characters"));
        }
        return credential;
    }
}
