package org.opengacha.server.wallet;

import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.opengacha.server.config.OpenGachaProperties;
import org.opengacha.server.wallet.WalletApi.EntryResponse;
import org.opengacha.server.wallet.WalletApi.HistoryResponse;
import org.opengacha.server.wallet.WalletApi.BalanceResponse;
import org.opengacha.server.wallet.WalletApi.WalletResponse;
import org.opengacha.wallet.Wallet;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The player's own currencies: {@code GET /me/wallet} and {@code GET /me/wallet/history}. */
@RestController
class WalletController {

    static final int MAX_HISTORY = 200;

    private final TransactionRunner transactions;
    private final Wallet wallet;
    private final OpenGachaProperties properties;

    WalletController(TransactionRunner transactions, Wallet wallet, OpenGachaProperties properties) {
        this.transactions = transactions;
        this.wallet = wallet;
        this.properties = properties;
    }

    @GetMapping("/me/wallet")
    WalletResponse balances() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return new WalletResponse(transactions.inTransaction(dsl ->
                wallet.balances(dsl, player.player(), properties.expiringSoon())).stream().map(BalanceResponse::of).toList());
    }

    @GetMapping("/me/wallet/history")
    HistoryResponse history(@RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > MAX_HISTORY) {
            throw new DomainException(new DomainError.Validation("limit", "must be between 1 and " + MAX_HISTORY));
        }
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return new HistoryResponse(transactions.inTransaction(dsl -> wallet.history(dsl, player.player(), limit))
                .stream().map(EntryResponse::of).toList());
    }
}
