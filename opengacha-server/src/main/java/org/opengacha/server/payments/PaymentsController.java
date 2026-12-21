package org.opengacha.server.payments;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.payments.Payments;
import org.opengacha.payments.Refunds;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.payments.store.StoreVerifier;
import org.opengacha.payments.store.StoreVerifiers;
import org.opengacha.payments.store.VerifiedPurchase;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.opengacha.server.payments.PaymentsApi.DebtResponse;
import org.opengacha.server.payments.PaymentsApi.PurchaseResponse;
import org.opengacha.server.payments.PaymentsApi.ReceiptRequest;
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

    PaymentsController(TransactionRunner transactions, StoreVerifiers verifiers, Payments payments, Refunds refunds) {
        this.transactions = transactions;
        this.verifiers = verifiers;
        this.payments = payments;
        this.refunds = refunds;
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
