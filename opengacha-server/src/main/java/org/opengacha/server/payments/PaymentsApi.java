package org.opengacha.server.payments;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.opengacha.payments.CreditOutcome;
import org.opengacha.payments.DebtStatus;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** JSON shapes of the payments API. */
final class PaymentsApi {

    private PaymentsApi() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ReceiptRequest(@Nullable String receipt) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PurchaseResponse(String purchaseId, String product, int quantity, List<GrantResponse> grants, boolean replayed) {

        static PurchaseResponse of(CreditOutcome outcome) {
            return new PurchaseResponse(outcome.purchaseId().toString(), outcome.productId(), outcome.quantity(),
                    outcome.lines().stream().map(line -> new GrantResponse(line.currency().value(), line.paid() ? "paid" : "free",
                            line.granted(), line.debtPaid())).toList(), outcome.replayed());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record GrantResponse(String currency, String kind, long amount, long debtPaid) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record DebtResponse(List<OwedResponse> debts, List<String> blocked, @Nullable Instant graceEndsAt, boolean endingSoon) {

        static DebtResponse of(DebtStatus status) {
            return new DebtResponse(
                    status.debts().stream().map(debt -> new OwedResponse(debt.currency().value(), debt.owed().value(), debt.since())).toList(),
                    status.debts().stream().flatMap(debt -> debt.blocks().stream()).distinct().sorted()
                            .map(block -> block.name().toLowerCase(Locale.ROOT)).toList(),
                    status.graceEndsAt(), status.endingSoon());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record OwedResponse(String currency, long owed, Instant since) {}
}
