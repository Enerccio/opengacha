package org.opengacha.rewards;

import java.util.List;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.wallet.GrantResult;

/**
 * What a grant did.
 *
 * @param grantId the grant record; currency and acquisitions it caused carry the source
 *     reference {@code grant:<id>}
 * @param replayed true if this grant had already been made: nothing changed now, and the lists
 *     are empty
 */
public record GrantOutcome(long grantId, boolean replayed, List<GrantResult> currencies, List<ItemAcquired> items) {

    public GrantOutcome {
        currencies = List.copyOf(currencies);
        items = List.copyOf(items);
    }
}
