package org.opengacha.account;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;

/** The enabled identity providers, by name. */
public final class IdentityVerifiers {

    private final Map<String, IdentityVerifier> verifiers = new TreeMap<>();

    public IdentityVerifiers(List<IdentityVerifier> verifiers) {
        for (IdentityVerifier verifier : verifiers) {
            if (this.verifiers.put(verifier.provider(), verifier) != null) {
                throw new IllegalArgumentException("Two verifiers for provider " + verifier.provider());
            }
        }
    }

    /** Checks the credential with the named provider. */
    public LoginIdentity verify(String provider, String credential) {
        IdentityVerifier verifier = provider == null ? null : verifiers.get(provider);
        if (verifier == null) {
            throw new DomainException(new DomainError.Validation("provider",
                    "Unknown identity provider '" + provider + "'; enabled: " + String.join(", ", verifiers.keySet())));
        }
        return new LoginIdentity(provider, verifier.verify(credential));
    }

    public List<String> providers() {
        return List.copyOf(verifiers.keySet());
    }
}
