package org.opengacha.payments.store;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.value.Money;

/**
 * A finished purchase, as the store confirms it.
 *
 * @param transactionId the store's ID of this purchase; it is credited once
 * @param storeProductId the product's ID in that store
 * @param price what the player paid in total, if the store reports it
 * @param account the player the client named when it started the purchase, if it did
 *     (see {@link AccountToken})
 * @param sandbox a test purchase that cost nothing
 */
public record VerifiedPurchase(String transactionId, String storeProductId, int quantity, Instant purchasedAt,
        @Nullable Money price, @Nullable PlayerId account, boolean sandbox) {

    public VerifiedPurchase {
        Objects.requireNonNull(storeProductId, "storeProductId");
        Objects.requireNonNull(purchasedAt, "purchasedAt");
        if (transactionId == null || transactionId.isBlank() || transactionId.length() > 255) {
            throw new IllegalArgumentException("A store transaction ID has 1-255 characters");
        }
        if (quantity < 1 || quantity > 1_000) {
            throw new IllegalArgumentException("Quantity must be 1-1000, got " + quantity);
        }
    }
}
