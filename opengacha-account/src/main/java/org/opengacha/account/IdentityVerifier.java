package org.opengacha.account;

/**
 * Checks a credential from one identity provider (a signed token from a platform login, for
 * example) and says who it belongs to. OpenGacha stores no passwords; logging in always goes
 * through a verifier.
 */
public interface IdentityVerifier {

    /** The provider's name, as clients send it, e.g. {@code dev}. */
    String provider();

    /**
     * @return the provider's stable ID of the person
     * @throws org.opengacha.common.error.DomainException {@code Unauthenticated} if the credential
     *     is not valid
     */
    String verify(String credential);
}
