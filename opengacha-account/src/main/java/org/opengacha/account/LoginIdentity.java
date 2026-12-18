package org.opengacha.account;

/**
 * Who someone is at an identity provider: the provider's name and its stable ID for the person.
 * One identity can own one account per region.
 */
public record LoginIdentity(String provider, String subject) {

    public LoginIdentity {
        if (provider == null || !provider.matches("[a-z][a-z0-9_]{0,31}")) {
            throw new IllegalArgumentException("Identity provider must be a lower-case slug, got: " + provider);
        }
        if (subject == null || subject.isEmpty() || subject.length() > 255) {
            throw new IllegalArgumentException("Identity subject must be 1 to 255 characters");
        }
    }

    @Override
    public String toString() {
        return provider + ":" + subject;
    }
}
