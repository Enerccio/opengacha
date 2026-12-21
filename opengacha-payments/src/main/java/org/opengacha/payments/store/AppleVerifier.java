package org.opengacha.payments.store;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.GeneralSecurityException;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Currency;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.value.Money;
import org.opengacha.wallet.Platform;
import tools.jackson.databind.JsonNode;

/**
 * Apple's App Store. The receipt is a StoreKit 2 signed transaction
 * ({@code VerificationResult.jwsRepresentation}); notifications are App Store Server Notifications
 * V2. Both are signed by Apple, so they are checked locally against Apple's root certificate
 * (Apple Root CA - G3) without calling Apple.
 */
public final class AppleVerifier implements StoreVerifier {

    // Apple marks the certificates that sign App Store data with these extensions
    private static final String LEAF_OID = "1.2.840.113635.100.6.11.1";
    private static final String INTERMEDIATE_OID = "1.2.840.113635.100.6.2.1";

    private final String bundleId;
    private final X509Certificate root;
    private final boolean allowSandbox;

    /** @param allowSandbox accepts test purchases, which cost nothing */
    public AppleVerifier(String bundleId, X509Certificate root, boolean allowSandbox) {
        this.bundleId = Objects.requireNonNull(bundleId, "bundleId");
        this.root = Objects.requireNonNull(root, "root");
        this.allowSandbox = allowSandbox;
    }

    @Override
    public Platform platform() {
        return Platform.APPLE;
    }

    @Override
    public VerifiedPurchase verifyReceipt(String receipt) {
        try {
            JsonNode transaction = transaction(receipt);
            if (!Jws.text(transaction, "revocationDate").isEmpty()) {
                throw new IllegalArgumentException("the purchase was refunded");
            }
            return new VerifiedPurchase(Jws.required(transaction, "transactionId"), Jws.required(transaction, "productId"),
                    Jws.quantity(transaction), Jws.millis(transaction, "purchaseDate"), price(transaction),
                    AccountToken.parse(Jws.text(transaction, "appAccountToken")),
                    !"Production".equals(Jws.text(transaction, "environment")));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new DomainException(new DomainError.Validation("receipt", "Not a valid App Store purchase: " + e.getMessage()));
        }
    }

    @Override
    public List<StoreNotification> verifyNotification(String body, @Nullable String authorization) {
        try {
            JsonNode envelope = Jws.json(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            JsonNode notification = verified(Jws.required(envelope, "signedPayload"));
            if (!"REFUND".equals(Jws.text(notification, "notificationType"))) {
                return List.of();
            }
            JsonNode data = notification.get("data");
            if (data == null) {
                throw new IllegalArgumentException("'data' is missing");
            }
            JsonNode transaction = transaction(Jws.required(data, "signedTransactionInfo"));
            boolean partial = "REFUND_PRORATED".equals(Jws.text(transaction, "revocationType"));
            Instant at = Jws.text(transaction, "revocationDate").isEmpty()
                    ? Jws.millis(notification, "signedDate") : Jws.millis(transaction, "revocationDate");
            return List.of(new StoreNotification(
                    partial ? StoreNotification.Kind.PARTIAL_REFUND : StoreNotification.Kind.REFUND,
                    Jws.required(notification, "notificationUUID"), Jws.required(transaction, "transactionId"), at));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new DomainException(new DomainError.Unauthenticated("Not a valid App Store notification: " + e.getMessage()));
        }
    }

    private JsonNode transaction(String jws) throws GeneralSecurityException {
        JsonNode transaction = verified(jws);
        if (!bundleId.equals(Jws.text(transaction, "bundleId"))) {
            throw new IllegalArgumentException("it is for another app");
        }
        if (!allowSandbox && !"Production".equals(Jws.text(transaction, "environment"))) {
            throw new IllegalArgumentException("sandbox purchases are not accepted here");
        }
        return transaction;
    }

    /** The payload, if its certificate chain leads to Apple's root and the leaf signed it. */
    private JsonNode verified(String text) throws GeneralSecurityException {
        Jws jws = Jws.parse(text);
        JsonNode x5c = jws.header().get("x5c");
        if (x5c == null || !x5c.isArray() || x5c.size() < 2 || x5c.size() > 4) {
            throw new IllegalArgumentException("it has no certificate chain");
        }
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        List<X509Certificate> chain = new ArrayList<>();
        for (int i = 0; i < 2; i++) { // leaf and intermediate; the root is ours, never the sender's
            chain.add((X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(Base64.getDecoder().decode(x5c.get(i).asString()))));
        }
        PKIXParameters parameters = new PKIXParameters(Set.of(new TrustAnchor(root, null)));
        parameters.setRevocationEnabled(false);
        parameters.setDate(Date.from(Jws.millis(jws.payload(), "signedDate"))); // Apple's certificates expire, purchases do not
        CertPathValidator.getInstance("PKIX").validate(factory.generateCertPath(chain), parameters);
        if (chain.get(0).getExtensionValue(LEAF_OID) == null || chain.get(1).getExtensionValue(INTERMEDIATE_OID) == null) {
            throw new IllegalArgumentException("its certificate is not one for App Store data");
        }
        if (!jws.signedBy(chain.get(0).getPublicKey(), "ES256")) {
            throw new IllegalArgumentException("its signature is wrong");
        }
        return jws.payload();
    }

    /** Apple reports prices in thousandths of the currency unit. */
    private static @Nullable Money price(JsonNode transaction) {
        String price = Jws.text(transaction, "price");
        String code = Jws.text(transaction, "currency");
        if (price.isEmpty() || code.isEmpty()) {
            return null;
        }
        Currency currency = Currency.getInstance(code);
        return new Money(new BigDecimal(price).movePointLeft(3).movePointRight(Math.max(0, currency.getDefaultFractionDigits()))
                .setScale(0, RoundingMode.HALF_UP).longValueExact(), currency);
    }
}
