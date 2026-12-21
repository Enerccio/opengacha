package org.opengacha.payments.store;

import java.time.Instant;

/**
 * A purchase the store reversed.
 *
 * @param notificationId the store's ID of the notification; the same one is handled once
 */
public record StoreNotification(Kind kind, String notificationId, String transactionId, Instant occurredAt) {

    public enum Kind {
        REFUND,
        /** The player's bank took the money back. */
        CHARGEBACK,
        /** Only part of the money went back: never clawed back automatically, an admin looks at it. */
        PARTIAL_REFUND
    }

    public StoreNotification {
        if (notificationId.isBlank() || notificationId.length() > 255 || transactionId.isBlank() || transactionId.length() > 255) {
            throw new IllegalArgumentException("Notification and transaction IDs have 1-255 characters");
        }
    }
}
