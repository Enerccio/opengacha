package org.opengacha.payments.store;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.wallet.Platform;

/** The stores this server accepts purchases from. */
public final class StoreVerifiers {

    private final Map<Platform, StoreVerifier> verifiers = new EnumMap<>(Platform.class);

    public StoreVerifiers(List<StoreVerifier> all) {
        for (StoreVerifier verifier : all) {
            if (verifiers.putIfAbsent(verifier.platform(), verifier) != null) {
                throw new IllegalArgumentException("Two verifiers for " + verifier.platform());
            }
        }
    }

    public Set<Platform> platforms() {
        return Set.copyOf(verifiers.keySet());
    }

    /** @throws DomainException {@code NotFound} if the platform is unknown or not enabled */
    public StoreVerifier of(String platform) {
        for (Map.Entry<Platform, StoreVerifier> entry : verifiers.entrySet()) {
            if (entry.getKey().name().toLowerCase(Locale.ROOT).equals(platform)) {
                return entry.getValue();
            }
        }
        throw new DomainException(new DomainError.NotFound("store", platform));
    }
}
