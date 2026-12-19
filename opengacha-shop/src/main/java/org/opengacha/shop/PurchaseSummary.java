package org.opengacha.shop;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** A purchase from the player's history. */
public record PurchaseSummary(
        UUID purchaseId,
        String shopId,
        int version,
        String offerId,
        int quantity,
        @Nullable String item,
        @Nullable String currency,
        long amount,
        String priceCurrency,
        long priceAmount,
        Instant at) {}
