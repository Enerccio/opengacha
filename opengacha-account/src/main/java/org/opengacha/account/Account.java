package org.opengacha.account;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;

/**
 * A player account. It belongs to exactly one region for good (design §14.2).
 *
 * @param jurisdiction ISO 3166-1 alpha-2 country of the player's legal home, if known
 * @param storeCountry ISO 3166-1 alpha-2 country of the storefront they buy in, if known
 * @param disabledAt set while the account cannot log in or play
 * @param flaggedAt set while the account waits for an admin's review; never shown to the player
 * @param paidRandomOptOut whether the player switched off paying for random rewards with paid currency
 */
public record Account(
        PlayerId id,
        RegionId region,
        AccountClass accountClass,
        @Nullable String displayName,
        @Nullable String jurisdiction,
        @Nullable String storeCountry,
        AgeStatus ageStatus,
        boolean guardianConsent,
        Instant createdAt,
        @Nullable Instant disabledAt,
        @Nullable Instant flaggedAt,
        boolean paidRandomOptOut) {

    public boolean disabled() {
        return disabledAt != null;
    }
}
