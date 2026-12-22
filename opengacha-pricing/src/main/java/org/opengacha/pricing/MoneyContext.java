package org.opengacha.pricing;

import org.jspecify.annotations.Nullable;
import org.opengacha.config.StoreProductsDef.Store;

/**
 * How the player buys currency, as their client reports it.
 *
 * @param platform the store; null if unknown, which takes the highest price of all stores
 * @param currency the ISO 4217 code their store charges; null to go by the account's country
 */
public record MoneyContext(@Nullable Store platform, @Nullable String currency) {

    public static final MoneyContext UNKNOWN = new MoneyContext(null, null);
}
