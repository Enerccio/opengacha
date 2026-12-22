package org.opengacha.payments;

import static org.opengacha.persistence.jooq.Tables.REFUND_EVENT;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT_GRANT;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT_LISTING;
import static org.opengacha.persistence.jooq.Tables.STORE_PURCHASE;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.common.value.Amount;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.payments.store.VerifiedPurchase;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.StorePurchaseRecord;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.GrantResult;
import org.opengacha.wallet.LotKind;
import org.opengacha.wallet.Platform;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

/**
 * Credits real-money purchases (design §12): one paid lot per purchase, plus its free bonuses,
 * exactly once per store transaction. Buying is never blocked, not even by a debt; what is bought
 * pays the debt down first.
 */
public final class Payments {

    private final Clock clock;
    private final RandomSource ids;
    private final Wallet wallet;

    public Payments(Clock clock, RandomSource ids, Wallet wallet) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.wallet = Objects.requireNonNull(wallet, "wallet");
    }

    /**
     * Credits a purchase a {@link org.opengacha.payments.store.StoreVerifier} confirmed. Sending
     * the same purchase again returns the first outcome.
     *
     * @throws DomainException {@code Forbidden} if the purchase was made for, or already credited
     *     to, another player; {@code Conflict} if it was refunded, or its product is not in any
     *     imported product list
     */
    public CreditOutcome credit(PlayerTransaction tx, Platform platform, VerifiedPurchase purchase) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        if (purchase.account() != null && !purchase.account().equals(player)) {
            throw otherPlayer();
        }
        StorePurchaseRecord earlier = find(dsl, platform, purchase.transactionId());
        if (earlier != null) {
            return replay(dsl, player, earlier);
        }
        if (dsl.fetchExists(REFUND_EVENT, REFUND_EVENT.PLATFORM.eq(platform.name()),
                REFUND_EVENT.STORE_TRANSACTION_ID.eq(purchase.transactionId()),
                REFUND_EVENT.KIND.ne(StoreNotification.Kind.PARTIAL_REFUND.name()))) {
            throw new DomainException(new DomainError.Conflict("This purchase was refunded"));
        }
        // the newest list that has the product: a late receipt for a retired product still counts
        var listing = dsl.selectFrom(STORE_PRODUCT_LISTING)
                .where(STORE_PRODUCT_LISTING.PLATFORM.eq(platform.name()),
                        STORE_PRODUCT_LISTING.STORE_PRODUCT_ID.eq(purchase.storeProductId()))
                .orderBy(STORE_PRODUCT_LISTING.VERSION.desc())
                .limit(1)
                .fetchOne();
        if (listing == null) {
            throw new DomainException(new DomainError.Conflict("Unknown product " + purchase.storeProductId()
                    + "; send the receipt again once it is configured"));
        }
        UUID id = UuidV7.next(clock, ids);
        int inserted = dsl.insertInto(STORE_PURCHASE)
                .set(STORE_PURCHASE.PURCHASE_ID, id)
                .set(STORE_PURCHASE.PLAYER_ID, player.value())
                .set(STORE_PURCHASE.REGION_ID, (short) player.region().value())
                .set(STORE_PURCHASE.PLATFORM, platform.name())
                .set(STORE_PURCHASE.STORE_TRANSACTION_ID, purchase.transactionId())
                .set(STORE_PURCHASE.PRODUCTS_VERSION, listing.getVersion())
                .set(STORE_PURCHASE.PRODUCT_ID, listing.getProductId())
                .set(STORE_PURCHASE.QUANTITY, purchase.quantity())
                .set(STORE_PURCHASE.PRICE_MINOR, purchase.price() == null ? null : purchase.price().minorUnits())
                .set(STORE_PURCHASE.PRICE_CURRENCY, purchase.price() == null ? null : purchase.price().currency().getCurrencyCode())
                .set(STORE_PURCHASE.SANDBOX, purchase.sandbox())
                .set(STORE_PURCHASE.PURCHASED_AT, at(purchase.purchasedAt()))
                .set(STORE_PURCHASE.CREDITED_AT, at(clock.instant()))
                .onConflict(STORE_PURCHASE.PLATFORM, STORE_PURCHASE.STORE_TRANSACTION_ID)
                .doNothing()
                .execute();
        if (inserted == 0) { // another player's transaction got there first
            throw otherPlayer();
        }
        List<CreditOutcome.Line> lines = new ArrayList<>();
        for (CreditOutcome.Line line : grants(dsl, listing.getVersion(), listing.getProductId(), purchase.quantity())) {
            GrantResult result = wallet.grant(tx, new Grant(line.currency(), new Amount(line.granted()),
                    line.paid() ? LotKind.PAID : LotKind.FREE, SourceType.IAP, line.paid() ? paidRef(id) : bonusRef(id),
                    platform, null, null));
            lines.add(new CreditOutcome.Line(line.currency(), line.paid(), line.granted(), result.debtPaid().value()));
        }
        Events.of(clock, "store_purchase_credited").player(tx).ref(id).with("platform", platform).with("product", listing.getProductId())
                .with("quantity", purchase.quantity()).with("sandbox", purchase.sandbox())
                .with("price_minor", purchase.price() == null ? null : purchase.price().minorUnits())
                .with("price_currency", purchase.price() == null ? null : purchase.price().currency().getCurrencyCode())
                .with("granted", lines.stream().map(line -> Events.map("currency", line.currency(), "paid", line.paid(), "amount", line.granted())).toList())
                .record(dsl);
        return new CreditOutcome(id, listing.getProductId(), purchase.quantity(), lines, false);
    }

    private static CreditOutcome replay(DSLContext dsl, PlayerId player, StorePurchaseRecord row) {
        if (row.getPlayerId() != player.value()) {
            throw otherPlayer();
        }
        return new CreditOutcome(row.getPurchaseId(), row.getProductId(), row.getQuantity(),
                grants(dsl, row.getProductsVersion(), row.getProductId(), row.getQuantity()), true);
    }

    /** What the product gives for a quantity, the paid currency first. */
    private static List<CreditOutcome.Line> grants(DSLContext dsl, int version, String product, int quantity) {
        return dsl.selectFrom(STORE_PRODUCT_GRANT)
                .where(STORE_PRODUCT_GRANT.VERSION.eq(version), STORE_PRODUCT_GRANT.PRODUCT_ID.eq(product))
                .orderBy(STORE_PRODUCT_GRANT.KIND.desc(), STORE_PRODUCT_GRANT.CURRENCY_ID)
                .fetch(row -> new CreditOutcome.Line(new CurrencyId(row.getCurrencyId()), row.getKind().equals(LotKind.PAID.name()),
                        Math.multiplyExact(row.getAmount(), (long) quantity), 0));
    }

    /** The products the list in force sells in a store. */
    public List<ProductView> products(DSLContext dsl, Platform platform) {
        return dsl.selectFrom(STORE_PRODUCT_LISTING)
                .where(STORE_PRODUCT_LISTING.VERSION.eq(dsl.select(org.jooq.impl.DSL.max(STORE_PRODUCT_LISTING.VERSION)).from(STORE_PRODUCT_LISTING)),
                        STORE_PRODUCT_LISTING.PLATFORM.eq(platform.name()))
                .orderBy(STORE_PRODUCT_LISTING.PRODUCT_ID)
                .fetch()
                .map(row -> new ProductView(row.getProductId(), row.getStoreProductId(),
                        grants(dsl, row.getVersion(), row.getProductId(), 1)));
    }

    /** The player's purchases, newest first. */
    public List<PurchaseSummary> history(DSLContext dsl, PlayerId player, int limit) {
        return dsl.select(STORE_PURCHASE.fields())
                .select(REFUND_EVENT.KIND, REFUND_EVENT.PROCESSED_AT)
                .from(STORE_PURCHASE)
                .leftJoin(REFUND_EVENT).on(REFUND_EVENT.PURCHASE_ID.eq(STORE_PURCHASE.PURCHASE_ID), REFUND_EVENT.OUTCOME.eq("REVERSED"))
                .where(STORE_PURCHASE.PLAYER_ID.eq(player.value()))
                .orderBy(STORE_PURCHASE.CREDITED_AT.desc(), STORE_PURCHASE.PURCHASE_ID.desc())
                .limit(limit)
                .fetch(row -> {
                    StorePurchaseRecord purchase = row.into(STORE_PURCHASE);
                    OffsetDateTime refunded = row.get(REFUND_EVENT.PROCESSED_AT);
                    return new PurchaseSummary(purchase.getPurchaseId(), Platform.valueOf(purchase.getPlatform()),
                            purchase.getStoreTransactionId(), purchase.getProductId(), purchase.getQuantity(),
                            purchase.getPriceMinor() == null ? null
                                    : org.opengacha.common.value.Money.of(purchase.getPriceMinor(), purchase.getPriceCurrency()),
                            purchase.getSandbox(), purchase.getCreditedAt().toInstant(),
                            refunded == null ? null : refunded.toInstant());
                });
    }

    static @Nullable StorePurchaseRecord find(DSLContext dsl, Platform platform, String transactionId) {
        return dsl.selectFrom(STORE_PURCHASE)
                .where(STORE_PURCHASE.PLATFORM.eq(platform.name()), STORE_PURCHASE.STORE_TRANSACTION_ID.eq(transactionId))
                .fetchOne();
    }

    static SourceRef paidRef(UUID purchase) {
        return new SourceRef("iap:" + purchase);
    }

    static SourceRef bonusRef(UUID purchase) {
        return new SourceRef("iap:" + purchase + ":bonus");
    }

    static OffsetDateTime at(java.time.Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static DomainException otherPlayer() {
        return new DomainException(new DomainError.Forbidden("This purchase belongs to another account"));
    }
}
