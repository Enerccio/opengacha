package org.opengacha.server.gacha;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.catalog.BannerView;
import org.opengacha.catalog.PullPricing;
import org.opengacha.gacha.BannerTarget;
import org.opengacha.gacha.Payment;
import org.opengacha.gacha.PullBatch;
import org.opengacha.gacha.PullResult;
import org.opengacha.gacha.PullSummary;
import org.opengacha.gacha.RewardGrant;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.server.pricing.PricingApi.Costs;
import org.opengacha.server.pricing.PricingApi.Estimate;
import org.opengacha.server.pricing.PricingApi.Price;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** JSON shapes of the gacha API. */
final class GachaApi {

    private GachaApi() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PullRequest(@Nullable String bannerId, @Nullable Integer count, @Nullable String idempotencyKey) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record RateTableRef(String id, int version) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PullResponse(String batchId, String bannerId, RateTableRef rateTable,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String target, List<PaymentResponse> payments,
            List<RollResponse> pulls, Instant at) {

        static PullResponse of(PullBatch batch) {
            return new PullResponse(batch.batchId().toString(), batch.banner().value(),
                    new RateTableRef(batch.rates().id(), batch.rates().version()), batch.target() == null ? null : batch.target().value(),
                    batch.payments().stream().map(PaymentResponse::of).toList(),
                    batch.pulls().stream().map(RollResponse::of).toList(), batch.at());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PaymentResponse(String currency, long perPull, int pulls, long paid, long free,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Estimate moneyEstimate) {

        static PaymentResponse of(Payment payment) {
            return new PaymentResponse(payment.currency().value(), payment.perPull().value(), payment.pulls(),
                    payment.spend().paid().value(), payment.spend().free().value(), Estimate.of(payment.estimate()));
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record RollResponse(String pullId, String kind, String item, String category, int rarity, boolean featured,
            String pityTriggered, @Nullable String outcome, @Nullable Integer copies, List<Amount> converted,
            List<Amount> rewards, List<RollResponse> secondary) {

        static RollResponse of(PullResult pull) {
            ItemAcquired acquisition = pull.acquisition();
            List<Amount> converted = acquisition == null ? List.of() : acquisition.grants().stream()
                    .map(grant -> new Amount(grant.entries().getFirst().currency().value(), null, grant.granted().value()))
                    .toList();
            return new RollResponse(pull.pullId().toString(), pull.kind().name(), pull.item().value(),
                    pull.category().value(), pull.rarity(), pull.featured(), pull.pityTriggered().name(),
                    acquisition == null ? null : acquisition.outcome().name(),
                    acquisition == null ? null : acquisition.copiesAfter(),
                    converted,
                    pull.rewards().stream().map(Amount::of).toList(),
                    pull.secondary().stream().map(RollResponse::of).toList());
        }
    }

    /** @param item what to aim at; null for nothing */
    record TargetRequest(@Nullable String item) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record TargetResponse(String bannerId, @Nullable String target, List<TargetChoice> choices) {

        static TargetResponse of(BannerTarget target) {
            return new TargetResponse(target.banner().value(), target.target() == null ? null : target.target().value(), target.choices().stream()
                    .map(c -> new TargetChoice(c.items().stream().map(Object::toString).toList(), c.points(), c.pointsToGuarantee())).toList());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record TargetChoice(List<String> items, int points, int pointsToGuarantee) {}

    /** An amount of a currency or copies of an item. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Amount(@Nullable String currency, @Nullable String item, long amount) {

        static Amount of(RewardGrant grant) {
            return new Amount(grant.currency() == null ? null : grant.currency().value(),
                    grant.item() == null ? null : grant.item().value(), grant.amount());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record BannersResponse(List<BannerResponse> banners) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record BannerResponse(String bannerId, String type, List<String> tags, String status, boolean paused, boolean available,
            Instant startsAt, Instant endsAt, RateTableRef rateTable, List<Price> cost, List<Integer> pullCounts,
            List<PullPrice> prices) {

        static BannerResponse of(BannerView view, @Nullable PullPricing pricing, PlayerTerms terms) {
            return new BannerResponse(view.banner().value(), view.type().value(),
                    view.tags().stream().map(Object::toString).sorted().toList(), view.status().name(), view.paused(),
                    view.available(), view.startsAt(), view.endsAt(),
                    new RateTableRef(view.rates().ref().id(), view.rates().ref().version()),
                    pricing == null ? List.of() : pricing.cost().stream()
                            .map(cost -> Price.of(cost.currency(), cost.amount(), terms)).toList(),
                    pricing == null ? List.of() : pricing.pullCounts(),
                    pricing == null ? List.of() : pricing.pullCounts().stream().map(count -> new PullPrice(count, pricing.cost().stream()
                            .map(cost -> Price.of(cost.currency(), Math.multiplyExact(cost.amount(), (long) count), terms)).toList())).toList());
        }
    }

    /** What a number of pulls costs in full with each way to pay. */
    record PullPrice(int pulls, List<Price> cost) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record RatesResponse(String bannerId, RateTableRef rateTable, String contentHash, Instant from, @Nullable Instant until,
            JsonNode disclosure, String markdown, @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Costs costs) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PityResponse(List<PoolResponse> pools) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PoolResponse(String pityPool, Map<String, Integer> counters) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record HistoryResponse(List<HistoryEntry> pulls) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record HistoryEntry(String pullId, String batchId, @Nullable String parentPullId, String bannerId, String kind,
            String item, int rarity, boolean featured, String pityTriggered, @Nullable String outcome, Instant at) {

        static HistoryEntry of(PullSummary pull) {
            return new HistoryEntry(pull.pullId().toString(), pull.batchId().toString(),
                    pull.parentPullId() == null ? null : pull.parentPullId().toString(), pull.banner().value(),
                    pull.kind().name(), pull.item().value(), pull.rarity(), pull.featured(), pull.pityTriggered().name(),
                    pull.outcome(), pull.at());
        }
    }
}
