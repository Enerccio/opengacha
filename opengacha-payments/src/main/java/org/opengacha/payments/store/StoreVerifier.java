package org.opengacha.payments.store;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.wallet.Platform;

/**
 * Checks what a client or a store sends against one platform's store. Nothing a verifier returns
 * comes from the client unverified. May call the store, so never use one inside a transaction.
 */
public interface StoreVerifier {

    Platform platform();

    /**
     * @param receipt what the platform's purchase API gave the client
     * @throws org.opengacha.common.error.DomainException {@code Validation} if the receipt is not
     *     genuine or not for a finished purchase, {@code Unavailable} if the store can't be asked
     */
    VerifiedPurchase verifyReceipt(String receipt);

    /**
     * The refunds and chargebacks in a store's server notification; empty if it is about something
     * else, which is not an error.
     *
     * @param authorization the request's {@code Authorization} header
     * @throws org.opengacha.common.error.DomainException {@code Unauthenticated} if the store did
     *     not send it
     */
    List<StoreNotification> verifyNotification(String body, @Nullable String authorization);
}
