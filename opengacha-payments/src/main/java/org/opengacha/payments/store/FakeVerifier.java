package org.opengacha.payments.store;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.value.Money;
import org.opengacha.wallet.Platform;
import tools.jackson.databind.JsonNode;

/**
 * Believes everything: receipts and notifications are the JSON of {@link WebVerifier}, unsigned.
 * Anyone can give themselves currency with it. For tests and local development only.
 */
public final class FakeVerifier implements StoreVerifier {

    private final Platform platform;

    public FakeVerifier(Platform platform) {
        this.platform = platform;
    }

    @Override
    public Platform platform() {
        return platform;
    }

    @Override
    public VerifiedPurchase verifyReceipt(String receipt) {
        try {
            JsonNode message = Jws.json(receipt.getBytes(StandardCharsets.UTF_8));
            return purchase(message, AccountToken.parse(Jws.text(message, "account")), true);
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw new DomainException(new DomainError.Validation("receipt", "Not a valid fake purchase: " + e.getMessage()));
        }
    }

    @Override
    public List<StoreNotification> verifyNotification(String body, @Nullable String authorization) {
        try {
            JsonNode message = Jws.json(body.getBytes(StandardCharsets.UTF_8));
            return List.of(new StoreNotification(
                    StoreNotification.Kind.valueOf(Jws.required(message, "type").toUpperCase(Locale.ROOT)),
                    Jws.required(message, "id"), Jws.required(message, "transaction_id"), Instant.parse(Jws.required(message, "at"))));
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw new DomainException(new DomainError.Validation("body", "Not a valid fake notification: " + e.getMessage()));
        }
    }

    static VerifiedPurchase purchase(JsonNode message, @Nullable PlayerId account, boolean sandbox) {
        String price = Jws.text(message, "price_minor");
        return new VerifiedPurchase(Jws.required(message, "transaction_id"), Jws.required(message, "product"), Jws.quantity(message),
                Instant.parse(Jws.required(message, "at")),
                price.isEmpty() ? null : Money.of(Long.parseLong(price), Jws.required(message, "currency")), account, sandbox);
    }
}
