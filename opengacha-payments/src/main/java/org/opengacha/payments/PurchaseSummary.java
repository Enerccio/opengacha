package org.opengacha.payments;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.value.Money;
import org.opengacha.wallet.Platform;

/** One store purchase in the player's history. {@code refundedAt} is set once it was reversed. */
public record PurchaseSummary(UUID purchaseId, Platform platform, String storeTransactionId, String productId, int quantity,
        @Nullable Money price, boolean sandbox, Instant creditedAt, @Nullable Instant refundedAt) {}
