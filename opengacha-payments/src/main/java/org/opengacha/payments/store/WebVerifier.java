package org.opengacha.payments.store;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.PlayerId;
import org.opengacha.wallet.Platform;
import tools.jackson.databind.JsonNode;

/**
 * A web shop: whatever takes the payment (a payment provider's webhook handler, say) signs what
 * happened with a secret shared with this server. Receipts and notifications are
 * {@code base64url(JSON) + "." + base64url(HMAC-SHA256(secret, first part))}, with this JSON:
 *
 * <pre>
 * { "type": "purchase", "transaction_id": "...", "product": "gems_60", "account": "&lt;player ID&gt;",
 *   "at": "2027-01-15T12:00:00Z", "quantity": 1, "price_minor": 99, "currency": "EUR" }
 * { "type": "refund" | "chargeback" | "partial_refund", "id": "...", "transaction_id": "...", "at": "..." }
 * </pre>
 */
public final class WebVerifier implements StoreVerifier {

    public static final int MIN_SECRET_LENGTH = 32;

    private final byte[] secret;

    public WebVerifier(String secret) {
        if (secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException("The web shop secret needs at least " + MIN_SECRET_LENGTH + " characters");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public Platform platform() {
        return Platform.WEB;
    }

    /** Signs a message; for the web shop's side, if it runs on the JVM. */
    public String sign(String json) {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        return payload + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac(payload));
    }

    @Override
    public VerifiedPurchase verifyReceipt(String receipt) {
        try {
            JsonNode message = verified(receipt);
            if (!"purchase".equals(Jws.text(message, "type"))) {
                throw new IllegalArgumentException("it is not a purchase");
            }
            PlayerId account = AccountToken.parse(Jws.required(message, "account"));
            if (account == null) {
                throw new IllegalArgumentException("'account' is not a player ID");
            }
            return FakeVerifier.purchase(message, account, false);
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw new DomainException(new DomainError.Validation("receipt", "Not a valid web purchase: " + e.getMessage()));
        }
    }

    @Override
    public List<StoreNotification> verifyNotification(String body, @Nullable String authorization) {
        try {
            JsonNode message = verified(body.strip());
            String type = Jws.required(message, "type");
            if (type.equals("purchase")) {
                return List.of();
            }
            return List.of(new StoreNotification(StoreNotification.Kind.valueOf(type.toUpperCase(Locale.ROOT)),
                    Jws.required(message, "id"), Jws.required(message, "transaction_id"), Instant.parse(Jws.required(message, "at"))));
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw new DomainException(new DomainError.Unauthenticated("Not a valid web notification: " + e.getMessage()));
        }
    }

    private JsonNode verified(String text) {
        int dot = text.indexOf('.');
        if (dot < 0 || !MessageDigest.isEqual(mac(text.substring(0, dot)), Jws.decode(text.substring(dot + 1)))) {
            throw new IllegalArgumentException("its signature is wrong");
        }
        return Jws.json(Jws.decode(text.substring(0, dot)));
    }

    private byte[] mac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
