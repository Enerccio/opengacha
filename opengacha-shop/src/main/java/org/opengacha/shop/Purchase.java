package org.opengacha.shop;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.ShopDef;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.pricing.MoneyEstimate;
import org.opengacha.wallet.GrantResult;
import org.opengacha.wallet.SpendResult;

/**
 * One purchase and what came of it.
 *
 * @param item the item bought, for item offers
 * @param acquisitions one per copy, in order
 * @param currency the currency bought, for currency offers
 * @param granted what the wallet granted, for currency offers
 * @param price the price of one purchase
 * @param spend the payment for all of them, with its paid/free split
 * @param estimate what the whole price is worth in money, if the player is shown it
 */
public record Purchase(
        UUID purchaseId,
        String shopId,
        int version,
        String offerId,
        int quantity,
        @Nullable ItemId item,
        List<ItemAcquired> acquisitions,
        @Nullable CurrencyId currency,
        @Nullable GrantResult granted,
        ShopDef.Price price,
        SpendResult spend,
        @Nullable MoneyEstimate estimate,
        Instant at) {

    public Purchase {
        acquisitions = List.copyOf(acquisitions);
    }
}
