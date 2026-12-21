package org.opengacha.server.wallet;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.wallet.BalanceView;
import org.opengacha.wallet.LedgerEntry;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** JSON shapes of the wallet API. */
final class WalletApi {

    private WalletApi() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record WalletResponse(List<BalanceResponse> balances) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record BalanceResponse(String currency, long amount, long paid, long free, long expiringSoon, @Nullable Instant nextExpiry,
            long debt) {

        static BalanceResponse of(BalanceView view) {
            return new BalanceResponse(view.currency().value(), view.amount().value(), view.paid().value(),
                    view.free().value(), view.expiringSoon().value(), view.nextExpiry(), view.debt().value());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record HistoryResponse(List<EntryResponse> entries) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record EntryResponse(String currency, long delta, long balanceAfter, String reason, String source,
            @Nullable Long overflow, Instant at) {

        static EntryResponse of(LedgerEntry entry) {
            return new EntryResponse(entry.currency().value(), entry.delta(), entry.balanceAfter(),
                    entry.reason().name(), entry.sourceType().name(), entry.overflowAmount(), entry.createdAt());
        }
    }
}
