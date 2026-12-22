package org.opengacha.shop;

import static org.opengacha.persistence.jooq.Tables.REGION;
import static org.opengacha.persistence.jooq.Tables.SHOP_LIMIT;
import static org.opengacha.persistence.jooq.Tables.SHOP_PURCHASE;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record2;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.catalog.BannerStatus;
import org.opengacha.catalog.BannerView;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.config.ShopDef;
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.MoneyEstimate;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.wallet.DebtBlock;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.GrantResult;
import org.opengacha.wallet.Restriction;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Spend;
import org.opengacha.wallet.SpendResult;
import org.opengacha.wallet.Wallet;

/**
 * Exchange shops (design §8.5): the offers a player sees, and buying one in a single transaction
 * under the player's lock: availability, limit, payment through the wallet's spend order, then
 * the goods, through acquisition for items (so a maxed copy converts as one from a pull would) or
 * as free currency. Ledger entries and acquisitions carry {@code shop:<purchase_id>}.
 *
 * <p>Idempotency is the caller's, as for pulls: wrap {@link #buy} in {@code IdempotencyStore}.
 */
public final class Shops {

    /** The most purchases of one offer in one request. */
    public static final int MAX_QUANTITY = 100;

    private final Clock clock;
    private final RandomSource ids;
    private final ShopVersions versions;
    private final Banners banners;
    private final Wallet wallet;
    private final Inventory inventory;
    private final PlayerPolicies policies;

    public Shops(Clock clock, RandomSource ids, ShopVersions versions, Banners banners, Wallet wallet, Inventory inventory,
            PlayerPolicies policies) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.versions = Objects.requireNonNull(versions, "versions");
        this.banners = Objects.requireNonNull(banners, "banners");
        this.wallet = Objects.requireNonNull(wallet, "wallet");
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.policies = Objects.requireNonNull(policies, "policies");
    }

    /** Every offer of every shop in force, as the player sees it now. */
    public List<OfferView> offers(DSLContext dsl, PlayerId player) {
        Instant now = clock.instant();
        RegionTime region = region(dsl, player);
        List<OfferView> views = new ArrayList<>();
        for (ShopDef shop : versions.inForce(dsl)) {
            for (ShopDef.Offer offer : shop.offers()) {
                views.add(view(dsl, player, region, shop, offer, now));
            }
        }
        return views;
    }

    /** The offers of one shop in force. */
    public List<OfferView> offers(DSLContext dsl, PlayerId player, String shopId) {
        Instant now = clock.instant();
        RegionTime region = region(dsl, player);
        ShopDef shop = shop(dsl, shopId);
        return shop.offers().stream().map(offer -> view(dsl, player, region, shop, offer, now)).toList();
    }

    private OfferView view(DSLContext dsl, PlayerId player, RegionTime region, ShopDef shop, ShopDef.Offer offer, Instant now) {
        Integer remaining = null;
        if (offer.limit() != null) {
            remaining = Math.max(0, offer.limit().perPlayer() - used(dsl, player, shop.id(), offer, region, now));
        }
        boolean available = unavailable(dsl, player, offer, now) == null && (remaining == null || remaining > 0);
        List<ItemId> choices = offer.goods() instanceof ShopDef.Goods.Featured featured
                ? List.copyOf(featured(dsl, player, featured, now))
                : List.of();
        return new OfferView(shop.id(), shop.version(), offer, available, choices, remaining);
    }

    /**
     * Buys an offer {@code quantity} times.
     *
     * @param choice the item picked, for a featured-items offer; must be null for other offers
     */
    public Purchase buy(PlayerTransaction tx, String shopId, String offerId, @Nullable ItemId choice, int quantity) {
        return buy(tx, shopId, offerId, choice, quantity, MoneyContext.UNKNOWN);
    }

    /**
     * As {@link #buy(PlayerTransaction, String, String, ItemId, int)}. A player who may not pay for
     * random rewards with paid currency can't buy other currency with it either: that currency could pay
     * for pulls. Items they can.
     *
     * @param money how the player buys currency, for the money estimate stored with the purchase
     */
    public Purchase buy(PlayerTransaction tx, String shopId, String offerId, @Nullable ItemId choice, int quantity, MoneyContext money) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        Instant now = clock.instant();
        if (quantity < 1 || quantity > MAX_QUANTITY) {
            throw new DomainException(new DomainError.Validation("quantity", "must be between 1 and " + MAX_QUANTITY));
        }
        wallet.requireNoDebt(tx, DebtBlock.EXCHANGE_SHOP);
        ShopDef shop = shop(dsl, shopId);
        ShopDef.Offer offer = shop.offers().stream().filter(o -> o.id().equals(offerId)).findFirst()
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("offer", shopId + "/" + offerId)));
        String reason = unavailable(dsl, player, offer, now);
        if (reason != null) {
            throw new DomainException(new DomainError.Conflict("Offer " + shopId + "/" + offerId + " is not available: " + reason));
        }

        ItemId item = null;
        CurrencyId currency = null;
        long amount;
        switch (offer.goods()) {
            case ShopDef.Goods.Item goods -> {
                if (choice != null && !choice.equals(goods.item())) {
                    throw new DomainException(new DomainError.Validation("item", "this offer sells only " + goods.item()));
                }
                item = goods.item();
                amount = Math.multiplyExact((long) goods.count(), quantity);
            }
            case ShopDef.Goods.Featured goods -> {
                List<ItemId> choices = List.copyOf(featured(dsl, player, goods, now));
                if (choice == null || !choices.contains(choice)) {
                    throw new DomainException(new DomainError.Validation("item", "choose one of " + choices));
                }
                item = choice;
                amount = quantity;
            }
            case ShopDef.Goods.Currency goods -> {
                if (choice != null) {
                    throw new DomainException(new DomainError.Validation("item", "this offer sells currency, not items"));
                }
                currency = goods.currency();
                amount = Math.multiplyExact(goods.amount(), quantity);
            }
        }

        RegionTime region = region(dsl, player);
        String period = LimitPeriod.ALL;
        if (offer.limit() != null) {
            period = LimitPeriod.of(offer.limit().reset(), now, region.zone(), region.dailyReset());
            int used = count(dsl, player, shopId, offerId, period);
            if (used + quantity > offer.limit().perPlayer()) {
                throw new DomainException(new DomainError.Conflict("Offer " + shopId + "/" + offerId + " is limited to "
                        + offer.limit().perPlayer() + (offer.limit().reset() == ShopDef.Reset.NEVER ? "" : " per "
                        + period(offer.limit().reset())) + "; " + used + " already bought"));
            }
        }

        UUID purchaseId = UuidV7.next(clock, ids);
        SourceRef ref = new SourceRef("shop:" + purchaseId);
        long price = Math.multiplyExact(offer.price().amount(), quantity);
        PlayerTerms terms = policies.terms(dsl, player, money);
        Restriction restriction = currency != null && !terms.paidRandomRewards() ? Restriction.FREE_ONLY : Restriction.ANY;
        if (restriction == Restriction.FREE_ONLY
                && wallet.spendable(dsl, player, offer.price().currency(), restriction).value() < price
                && wallet.spendable(dsl, player, offer.price().currency()).value() >= price) {
            throw new DomainException(new DomainError.Restricted("paid_random_rewards", (terms.optedOut()
                    ? "You switched off pulls with paid currency" : "Pulls with paid currency are not allowed for this account")
                    + ", so it can't buy currency for them either"));
        }
        SpendResult spend = wallet.spend(tx, Spend.of(offer.price().currency(), price, SourceType.SHOP, ref).only(restriction));
        MoneyEstimate estimate = terms.estimate(offer.price().currency(), price).orElse(null);
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        dsl.insertInto(SHOP_PURCHASE)
                .set(SHOP_PURCHASE.PURCHASE_ID, purchaseId)
                .set(SHOP_PURCHASE.PLAYER_ID, player.value())
                .set(SHOP_PURCHASE.REGION_ID, (short) player.region().value())
                .set(SHOP_PURCHASE.SHOP_ID, shopId)
                .set(SHOP_PURCHASE.SHOP_VERSION, shop.version())
                .set(SHOP_PURCHASE.OFFER_ID, offerId)
                .set(SHOP_PURCHASE.PERIOD, period)
                .set(SHOP_PURCHASE.QUANTITY, quantity)
                .set(SHOP_PURCHASE.ITEM_ID, item == null ? null : item.value())
                .set(SHOP_PURCHASE.ITEM_COUNT, item == null ? null : Math.toIntExact(amount))
                .set(SHOP_PURCHASE.GRANT_CURRENCY_ID, currency == null ? null : currency.value())
                .set(SHOP_PURCHASE.GRANT_AMOUNT, currency == null ? null : amount)
                .set(SHOP_PURCHASE.PRICE_CURRENCY_ID, offer.price().currency().value())
                .set(SHOP_PURCHASE.PRICE_AMOUNT, price)
                .set(SHOP_PURCHASE.FUNDED_PAID, spend.paid().value())
                .set(SHOP_PURCHASE.FUNDED_FREE, spend.free().value())
                .set(SHOP_PURCHASE.ESTIMATE_MINOR, estimate == null ? null : estimate.money().minorUnits())
                .set(SHOP_PURCHASE.ESTIMATE_CURRENCY, estimate == null ? null : estimate.money().currency().getCurrencyCode())
                .set(SHOP_PURCHASE.ESTIMATE_METHOD, estimate == null ? null : estimate.method().name())
                .set(SHOP_PURCHASE.PRICE_CATALOG_VERSION, estimate == null ? null : estimate.priceCatalogVersion())
                .set(SHOP_PURCHASE.ESTIMATE_SHOWN, estimate == null ? null : terms.showsEstimates())
                .set(SHOP_PURCHASE.CREATED_AT, at)
                .execute();

        List<ItemAcquired> acquisitions = new ArrayList<>();
        GrantResult granted = null;
        if (item != null) {
            for (long copy = 0; copy < amount; copy++) {
                acquisitions.add(inventory.acquire(tx, item, SourceType.SHOP, ref));
            }
        } else {
            granted = wallet.grant(tx, Grant.free(currency, amount, SourceType.SHOP, ref));
        }
        if (offer.limit() != null) {
            dsl.insertInto(SHOP_LIMIT)
                    .set(SHOP_LIMIT.PLAYER_ID, player.value())
                    .set(SHOP_LIMIT.REGION_ID, (short) player.region().value())
                    .set(SHOP_LIMIT.SHOP_ID, shopId)
                    .set(SHOP_LIMIT.OFFER_ID, offerId)
                    .set(SHOP_LIMIT.PERIOD, period)
                    .set(SHOP_LIMIT.COUNT, quantity)
                    .set(SHOP_LIMIT.UPDATED_AT, at)
                    .onConflict(SHOP_LIMIT.PLAYER_ID, SHOP_LIMIT.SHOP_ID, SHOP_LIMIT.OFFER_ID, SHOP_LIMIT.PERIOD)
                    .doUpdate()
                    .set(SHOP_LIMIT.COUNT, SHOP_LIMIT.COUNT.plus(quantity))
                    .set(SHOP_LIMIT.UPDATED_AT, at)
                    .execute();
        }
        Events.of(now, "shop_purchase_made").player(tx).ref(purchaseId).with("shop", shopId).with("shop_version", shop.version())
                .with("offer", offerId).with("quantity", quantity).with("item", item).with("currency", currency).with("amount", amount)
                .with("price_currency", offer.price().currency()).with("paid", spend.paid()).with("free", spend.free()).record(dsl);
        return new Purchase(purchaseId, shopId, shop.version(), offerId, quantity, item, acquisitions, currency, granted,
                offer.price(), spend, terms.showsEstimates() ? estimate : null, now);
    }

    /** The player's purchases, newest first. */
    public List<PurchaseSummary> history(DSLContext dsl, PlayerId player, int limit) {
        return dsl.selectFrom(SHOP_PURCHASE)
                .where(SHOP_PURCHASE.PLAYER_ID.eq(player.value()))
                .orderBy(SHOP_PURCHASE.CREATED_AT.desc(), SHOP_PURCHASE.PURCHASE_ID.desc())
                .limit(limit)
                .fetch(row -> new PurchaseSummary(row.getPurchaseId(), row.getShopId(), row.getShopVersion(), row.getOfferId(),
                        row.getQuantity(), row.getItemId(), row.getGrantCurrencyId(),
                        row.getItemId() != null ? row.getItemCount() : row.getGrantAmount(),
                        row.getPriceCurrencyId(), row.getPriceAmount(), row.getCreatedAt().toInstant()));
    }

    // ---------------------------------------------------------------- helpers

    private ShopDef shop(DSLContext dsl, String shopId) {
        return versions.inForce(dsl, shopId)
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("shop", shopId)));
    }

    /** Why the offer cannot be bought now, ignoring its limit; null if it can. */
    private @Nullable String unavailable(DSLContext dsl, PlayerId player, ShopDef.Offer offer, Instant now) {
        ShopDef.Availability available = offer.available();
        if (available.from() != null && now.isBefore(available.from())) {
            return "it opens at " + available.from();
        }
        if (available.to() != null && !now.isBefore(available.to())) {
            return "it closed at " + available.to();
        }
        if (available.whileBannerLive() != null) {
            Optional<BannerView> banner = banners.view(dsl, available.whileBannerLive(), player.region(), now);
            if (banner.isEmpty() || banner.get().status() != BannerStatus.LIVE) {
                return "banner " + available.whileBannerLive() + " is not live";
            }
        }
        if (offer.goods() instanceof ShopDef.Goods.Featured featured && featured(dsl, player, featured, now).isEmpty()) {
            return "banner " + featured.banner() + " has no featured items here";
        }
        return null;
    }

    /** The featured items of the rate table the banner is bound to in the player's region now. */
    private java.util.Set<ItemId> featured(DSLContext dsl, PlayerId player, ShopDef.Goods.Featured goods, Instant now) {
        return banners.view(dsl, goods.banner(), player.region(), now)
                .map(view -> ShopDef.featured(view.rates().table().table(), goods.rarity()))
                .orElse(java.util.Set.of());
    }

    private int used(DSLContext dsl, PlayerId player, String shopId, ShopDef.Offer offer, RegionTime region, Instant now) {
        return count(dsl, player, shopId, offer.id(),
                LimitPeriod.of(offer.limit().reset(), now, region.zone(), region.dailyReset()));
    }

    private static int count(DSLContext dsl, PlayerId player, String shopId, String offerId, String period) {
        Integer count = dsl.select(SHOP_LIMIT.COUNT).from(SHOP_LIMIT)
                .where(SHOP_LIMIT.PLAYER_ID.eq(player.value()), SHOP_LIMIT.SHOP_ID.eq(shopId),
                        SHOP_LIMIT.OFFER_ID.eq(offerId), SHOP_LIMIT.PERIOD.eq(period))
                .fetchOne(SHOP_LIMIT.COUNT);
        return count == null ? 0 : count;
    }

    private static String period(ShopDef.Reset reset) {
        return switch (reset) {
            case DAILY -> "day";
            case WEEKLY -> "week";
            case MONTHLY -> "month";
            case NEVER -> "account";
        };
    }

    private record RegionTime(ZoneId zone, LocalTime dailyReset) {}

    private static RegionTime region(DSLContext dsl, PlayerId player) {
        Record2<String, LocalTime> row = dsl.select(REGION.TIMEZONE, REGION.DAILY_RESET).from(REGION)
                .where(REGION.REGION_ID.eq((short) player.region().value()))
                .fetchOne();
        if (row == null) {
            throw new IllegalStateException("Region " + player.region() + " of player " + player + " does not exist");
        }
        return new RegionTime(ZoneId.of(row.value1()), row.value2());
    }
}
