package org.opengacha.server.shop;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.ShopDef;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.server.pricing.PricingApi.Price;
import org.opengacha.shop.OfferView;
import org.opengacha.shop.Purchase;
import org.opengacha.shop.PurchaseSummary;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** JSON shapes of the shop API. */
final class ShopApi {

    private ShopApi() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record BuyRequest(@Nullable String offerId, @Nullable String item, @Nullable Integer quantity, @Nullable String idempotencyKey) {}

    /** An amount of a currency or copies of an item. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Amount(@Nullable String currency, @Nullable String item, long amount) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ShopsResponse(List<ShopResponse> shops) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ShopResponse(String shopId, int version, List<OfferResponse> offers) {}

    /**
     * @param goods what one purchase gives; for a featured-items offer, {@code choices} lists the
     *     items to pick from and {@code goods.item} is null
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record OfferResponse(String offerId, Amount goods, List<String> choices, Price price, boolean available,
            @Nullable Integer limit, @Nullable String reset, @Nullable Integer remaining, @Nullable Instant availableFrom,
            @Nullable Instant availableTo, @Nullable String whileBannerLive) {

        static OfferResponse of(OfferView view, PlayerTerms terms) {
            ShopDef.Offer offer = view.offer();
            Amount goods = switch (offer.goods()) {
                case ShopDef.Goods.Item item -> new Amount(null, item.item().value(), item.count());
                case ShopDef.Goods.Featured featured -> new Amount(null, null, 1);
                case ShopDef.Goods.Currency currency -> new Amount(currency.currency().value(), null, currency.amount());
            };
            return new OfferResponse(offer.id(), goods, view.choices().stream().map(Object::toString).toList(),
                    Price.of(offer.price().currency(), offer.price().amount(), terms), view.available(),
                    offer.limit() == null ? null : offer.limit().perPlayer(),
                    offer.limit() == null ? null : offer.limit().reset().name(), view.remaining(),
                    offer.available().from(), offer.available().to(),
                    offer.available().whileBannerLive() == null ? null : offer.available().whileBannerLive().value());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PurchaseResponse(String purchaseId, String shopId, int version, String offerId, int quantity, Amount unitPrice,
            Price price, long paid, long free, @Nullable Amount currency, List<AcquisitionResponse> items, Instant at) {

        static PurchaseResponse of(Purchase purchase) {
            ShopDef.Price unit = purchase.price();
            return new PurchaseResponse(purchase.purchaseId().toString(), purchase.shopId(), purchase.version(),
                    purchase.offerId(), purchase.quantity(), new Amount(unit.currency().value(), null, unit.amount()),
                    Price.of(unit.currency(), purchase.spend().paid().value() + purchase.spend().free().value(), purchase.estimate()),
                    purchase.spend().paid().value(), purchase.spend().free().value(),
                    purchase.currency() == null ? null
                            : new Amount(purchase.currency().value(), null, purchase.granted().granted().value()),
                    purchase.acquisitions().stream().map(AcquisitionResponse::of).toList(), purchase.at());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record AcquisitionResponse(String item, String outcome, int copies, List<Amount> converted) {

        static AcquisitionResponse of(ItemAcquired acquired) {
            return new AcquisitionResponse(acquired.item().value(), acquired.outcome().name(), acquired.copiesAfter(),
                    acquired.grants().stream()
                            .map(grant -> new Amount(grant.entries().getFirst().currency().value(), null, grant.granted().value()))
                            .toList());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record HistoryResponse(List<HistoryEntry> purchases) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record HistoryEntry(String purchaseId, String shopId, int version, String offerId, int quantity, Amount goods, Amount price,
            Instant at) {

        static HistoryEntry of(PurchaseSummary purchase) {
            return new HistoryEntry(purchase.purchaseId().toString(), purchase.shopId(), purchase.version(), purchase.offerId(),
                    purchase.quantity(), new Amount(purchase.currency(), purchase.item(), purchase.amount()),
                    new Amount(purchase.priceCurrency(), null, purchase.priceAmount()), purchase.at());
        }
    }
}
