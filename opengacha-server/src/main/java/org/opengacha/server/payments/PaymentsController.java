package org.opengacha.server.payments;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.config.PriceCatalogDef;
import org.opengacha.config.StoreProductsDef.Store;
import org.opengacha.payments.Payments;
import org.opengacha.payments.Refunds;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.payments.store.StoreVerifier;
import org.opengacha.payments.store.StoreVerifiers;
import org.opengacha.payments.store.VerifiedPurchase;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.opengacha.server.payments.PaymentsApi.DebtResponse;
import org.opengacha.server.payments.PaymentsApi.ProductResponse;
import org.opengacha.server.payments.PaymentsApi.ProductsResponse;
import org.opengacha.server.payments.PaymentsApi.PurchaseResponse;
import org.opengacha.server.payments.PaymentsApi.ReceiptRequest;
import org.opengacha.wallet.Platform;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Real-money purchases.
 *
 * <pre>
 * GET  /payments/{platform}/products       what is on sale, and whether this player may buy it
 * POST /payments/{platform}/receipts       credit a purchase; sending it again is safe
 * POST /payments/{platform}/notifications  refunds, sent and signed by the store    (open)
 * GET  /me/debt                            what the player owes after a refund, and until when
 * </pre>
 *
 * {@code platform} is {@code apple}, {@code google} or {@code web}, if this server has it enabled.
 */
@RestController
class PaymentsController {

    static final int MAX_BODY = 256 * 1024;

    private final TransactionRunner transactions;
    private final StoreVerifiers verifiers;
    private final Payments payments;
    private final Refunds refunds;
    private final CatalogDocuments documents;
    private final PlayerPolicies policies;

    PaymentsController(TransactionRunner transactions, StoreVerifiers verifiers, Payments payments, Refunds refunds,
            CatalogDocuments documents, PlayerPolicies policies) {
        this.transactions = transactions;
        this.verifiers = verifiers;
        this.payments = payments;
        this.refunds = refunds;
        this.documents = documents;
        this.policies = policies;
    }

    /** {@code can_buy} false means the client must not offer purchases; a receipt is still credited, as it is already paid. */
    @GetMapping("/payments/{platform}/products")
    ProductsResponse products(@PathVariable String platform) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        Platform store = verifiers.of(platform).platform();
        Store priced = Store.valueOf(store.name());
        return transactions.inTransaction(dsl -> {
            Map<String, PriceCatalogDef.Pack> packs = new HashMap<>();
            documents.prices(dsl).ifPresent(catalog -> catalog.packs().forEach(pack -> packs.put(pack.product(), pack)));
            return new ProductsResponse(policies.terms(dsl, player.player(), new MoneyContext(priced, null)).paidCurrency(),
                    payments.products(dsl, store).stream().map(p -> ProductResponse.of(p, packs.get(p.productId()), priced)).toList());
        });
    }

    @PostMapping("/payments/{platform}/receipts")
    PurchaseResponse receipt(@PathVariable String platform, @RequestBody ReceiptRequest request) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        if (request.receipt() == null || request.receipt().isBlank() || request.receipt().length() > MAX_BODY) {
            throw new DomainException(new DomainError.Validation("receipt", "A receipt is required"));
        }
        StoreVerifier verifier = verifiers.of(platform);
        VerifiedPurchase purchase = verifier.verifyReceipt(request.receipt()); // may call the store: not in the transaction
        return PurchaseResponse.of(transactions.inPlayerTransaction(player.player(),
                tx -> payments.credit(tx, verifier.platform(), purchase)));
    }

    /** Only stores the refund and answers, as stores expect; a job processes it. */
    @PostMapping("/payments/{platform}/notifications")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void notification(@PathVariable String platform, @RequestHeader(name = "Authorization", required = false) @Nullable String authorization,
            HttpServletRequest request) throws IOException {
        StoreVerifier verifier = verifiers.of(platform);
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1); // open to anyone: never read without a limit
        if (body.length > MAX_BODY) {
            throw new DomainException(new DomainError.Validation("body", "must be at most " + MAX_BODY + " bytes"));
        }
        List<StoreNotification> notifications = verifier.verifyNotification(new String(body, StandardCharsets.UTF_8), authorization);
        if (!notifications.isEmpty()) {
            transactions.inTransaction(dsl -> refunds.receive(dsl, verifier.platform(), notifications));
        }
    }

    @GetMapping("/me/debt")
    DebtResponse debt() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return DebtResponse.of(transactions.inTransaction(dsl -> refunds.status(dsl, player.player())));
    }
}
