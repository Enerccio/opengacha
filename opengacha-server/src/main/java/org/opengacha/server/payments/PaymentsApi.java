package org.opengacha.server.payments;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.PriceCatalogDef;
import org.opengacha.config.StoreProductsDef.Store;
import org.opengacha.payments.CreditOutcome;
import org.opengacha.payments.DebtStatus;
import org.opengacha.payments.ProductView;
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
    record ProductsResponse(boolean canBuy, List<ProductResponse> products) {}

    /** @param prices what the price catalog says it costs there; the store's own price is what counts */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ProductResponse(String product, String storeProductId, boolean promotional, List<ProductGrant> grants, List<MoneyPrice> prices) {

        static ProductResponse of(ProductView product, PriceCatalogDef.@Nullable Pack pack, Store store) {
            return new ProductResponse(product.productId(), product.storeProductId(), pack != null && pack.promotional(),
                    product.grants().stream().map(line -> new ProductGrant(line.currency().value(), line.paid() ? "paid" : "free", line.granted())).toList(),
                    pack == null ? List.of() : pack.prices().getOrDefault(store, java.util.Map.of()).entrySet().stream()
                            .map(price -> new MoneyPrice(price.getValue(), price.getKey())).toList());
        }
    }

    record ProductGrant(String currency, String kind, long amount) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record MoneyPrice(long amountMinor, String currency) {}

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
