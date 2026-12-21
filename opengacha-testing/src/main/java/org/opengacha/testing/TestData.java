package org.opengacha.testing;

import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULES_VERSION;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE_GRANT;
import static org.opengacha.persistence.jooq.Tables.CATEGORY;
import static org.opengacha.persistence.jooq.Tables.CURRENCY;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE_RULE;
import static org.opengacha.persistence.jooq.Tables.ITEM;
import static org.opengacha.persistence.jooq.Tables.PLAYER;
import static org.opengacha.persistence.jooq.Tables.REGION;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCTS_VERSION;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT_GRANT;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT_LISTING;

import java.time.Clock;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;

/**
 * Creates the rows most tests need. IDs count up from 1, so a test's data is predictable.
 *
 * <p>Create one per test (the {@link PersistenceTest} extension does); its counters assume an
 * empty database.
 */
public final class TestData {

    private final PostgresFixture fixture;
    private final Clock clock;
    private final AtomicInteger nextRegion = new AtomicInteger(1);
    private final AtomicLong nextPlayer = new AtomicLong(1);
    private @Nullable RegionId defaultRegion;

    public TestData(PostgresFixture fixture, Clock clock) {
        this.fixture = fixture;
        this.clock = clock;
    }

    /** The default test region, created on first use. */
    public synchronized RegionId region() {
        if (defaultRegion == null) {
            defaultRegion = region("test_region", "UTC");
        }
        return defaultRegion;
    }

    /** A new region with a 04:00 daily reset. */
    public RegionId region(String code, String timezone) {
        RegionId id = new RegionId(nextRegion.getAndIncrement());
        fixture.dsl()
                .insertInto(REGION)
                .set(REGION.REGION_ID, (short) id.value())
                .set(REGION.CODE, code)
                .set(REGION.TIMEZONE, timezone)
                .set(REGION.DAILY_RESET, LocalTime.of(4, 0))
                .set(REGION.CREATED_AT, now())
                .execute();
        return id;
    }

    /** A new ordinary player in the default region. */
    public PlayerId player() {
        return player(region());
    }

    /** A new ordinary player in the given region. */
    public PlayerId player(RegionId region) {
        return player(region, "PLAYER");
    }

    /** A new player with the given account class: PLAYER, TESTER, STREAMER or STAFF. */
    public PlayerId player(RegionId region, String accountClass) {
        PlayerId id = PlayerId.of(region, nextPlayer.getAndIncrement());
        fixture.dsl()
                .insertInto(PLAYER)
                .set(PLAYER.PLAYER_ID, id.value())
                .set(PLAYER.REGION_ID, (short) region.value())
                .set(PLAYER.ACCOUNT_CLASS, accountClass)
                .set(PLAYER.CREATED_AT, now())
                .set(PLAYER.UPDATED_AT, now())
                .execute();
        return id;
    }

    // ---------------------------------------------------------------- catalog rows

    /** A global currency with the default spend order: PREMIUM, STANDARD or TOKEN. */
    public void currency(String id, String kind) {
        fixture.dsl()
                .insertInto(CURRENCY)
                .set(CURRENCY.CURRENCY_ID, id)
                .set(CURRENCY.KIND, kind)
                .set(CURRENCY.SCOPE_TYPE, "GLOBAL")
                .set(CURRENCY.SPEND_ORDER, new String[] {"FREE_EXPIRING", "FREE", "PAID"})
                .set(CURRENCY.CREATED_AT, now())
                .set(CURRENCY.UPDATED_AT, now())
                .execute();
    }

    /** An item category; {@code acquisitionRules} may be null. */
    public void category(String id, @Nullable String acquisitionRules) {
        fixture.dsl()
                .insertInto(CATEGORY)
                .set(CATEGORY.CATEGORY_ID, id)
                .set(CATEGORY.ACQUISITION, acquisitionRules)
                .set(CATEGORY.CREATED_AT, now())
                .set(CATEGORY.UPDATED_AT, now())
                .execute();
    }

    public void item(String id, String category, int rarity) {
        fixture.dsl()
                .insertInto(ITEM)
                .set(ITEM.ITEM_ID, id)
                .set(ITEM.CATEGORY_ID, category)
                .set(ITEM.RARITY, (short) rarity)
                .set(ITEM.TAGS, new String[0])
                .set(ITEM.CREATED_AT, now())
                .set(ITEM.UPDATED_AT, now())
                .execute();
    }

    /** A version of acquisition rules, without rules yet. */
    public void acquisitionRules(String rulesId, int version) {
        fixture.dsl()
                .insertInto(ACQUISITION_RULES_VERSION)
                .set(ACQUISITION_RULES_VERSION.RULES_ID, rulesId)
                .set(ACQUISITION_RULES_VERSION.VERSION, version)
                .set(ACQUISITION_RULES_VERSION.CONTENT_HASH, "0".repeat(63) + version % 10)
                .set(ACQUISITION_RULES_VERSION.CREATED_AT, now())
                .set(ACQUISITION_RULES_VERSION.CREATED_BY, "test")
                .execute();
    }

    /**
     * One rule of an acquisition rules version.
     *
     * @param subject {@code rarity:<n>} or {@code item:<id>}
     * @param onDuplicate currency ID to amount
     * @param onMaxed currency ID to amount
     */
    public void acquisitionRule(String rulesId, int version, String subject, @Nullable Integer maxCopies,
            Map<String, Long> onDuplicate, Map<String, Long> onMaxed) {
        fixture.dsl()
                .insertInto(ACQUISITION_RULE)
                .set(ACQUISITION_RULE.RULES_ID, rulesId)
                .set(ACQUISITION_RULE.VERSION, version)
                .set(ACQUISITION_RULE.SUBJECT, subject)
                .set(ACQUISITION_RULE.MAX_COPIES, maxCopies)
                .execute();
        ruleGrants(rulesId, version, subject, "DUPLICATE", onDuplicate);
        ruleGrants(rulesId, version, subject, "MAXED_CONVERTED", onMaxed);
    }

    private void ruleGrants(String rulesId, int version, String subject, String outcome, Map<String, Long> grants) {
        grants.forEach((currency, amount) -> fixture.dsl()
                .insertInto(ACQUISITION_RULE_GRANT)
                .set(ACQUISITION_RULE_GRANT.RULES_ID, rulesId)
                .set(ACQUISITION_RULE_GRANT.VERSION, version)
                .set(ACQUISITION_RULE_GRANT.SUBJECT, subject)
                .set(ACQUISITION_RULE_GRANT.OUTCOME, outcome)
                .set(ACQUISITION_RULE_GRANT.CURRENCY_ID, currency)
                .set(ACQUISITION_RULE_GRANT.AMOUNT, amount)
                .execute());
    }

    /** A version of the store product list, without products yet. */
    public void storeProducts(int version) {
        fixture.dsl()
                .insertInto(STORE_PRODUCTS_VERSION)
                .set(STORE_PRODUCTS_VERSION.VERSION, version)
                .set(STORE_PRODUCTS_VERSION.CONTENT_HASH, "0".repeat(63) + version % 10)
                .set(STORE_PRODUCTS_VERSION.CREATED_AT, now())
                .set(STORE_PRODUCTS_VERSION.CREATED_BY, "test")
                .execute();
    }

    /**
     * A product sold under its own ID in every store.
     *
     * @param paid amount of the paid currency
     * @param bonus free currency ID to amount
     */
    public void storeProduct(int version, String id, String currency, long paid, Map<String, Long> bonus) {
        fixture.dsl().insertInto(STORE_PRODUCT).set(STORE_PRODUCT.VERSION, version).set(STORE_PRODUCT.PRODUCT_ID, id).execute();
        for (String platform : List.of("APPLE", "GOOGLE", "WEB")) {
            fixture.dsl()
                    .insertInto(STORE_PRODUCT_LISTING)
                    .set(STORE_PRODUCT_LISTING.VERSION, version)
                    .set(STORE_PRODUCT_LISTING.PLATFORM, platform)
                    .set(STORE_PRODUCT_LISTING.STORE_PRODUCT_ID, id)
                    .set(STORE_PRODUCT_LISTING.PRODUCT_ID, id)
                    .execute();
        }
        storeProductGrant(version, id, currency, "PAID", paid);
        bonus.forEach((free, amount) -> storeProductGrant(version, id, free, "FREE", amount));
    }

    private void storeProductGrant(int version, String id, String currency, String kind, long amount) {
        fixture.dsl()
                .insertInto(STORE_PRODUCT_GRANT)
                .set(STORE_PRODUCT_GRANT.VERSION, version)
                .set(STORE_PRODUCT_GRANT.PRODUCT_ID, id)
                .set(STORE_PRODUCT_GRANT.CURRENCY_ID, currency)
                .set(STORE_PRODUCT_GRANT.KIND, kind)
                .set(STORE_PRODUCT_GRANT.AMOUNT, amount)
                .execute();
    }

    /** What a grant source may grant, and its limits (null for none). */
    public record SourceRule(String subject, @Nullable Long maxPerGrant, @Nullable Long maxPerDay, @Nullable Long approvalAbove) {
        public static SourceRule allow(String subject) {
            return new SourceRule(subject, null, null, null);
        }
    }

    public void grantSource(String id, List<String> requires, SourceRule... rules) {
        fixture.dsl()
                .insertInto(GRANT_SOURCE)
                .set(GRANT_SOURCE.SOURCE_ID, id)
                .set(GRANT_SOURCE.REQUIRES, requires.toArray(String[]::new))
                .set(GRANT_SOURCE.POLICY, "test")
                .set(GRANT_SOURCE.CREATED_AT, now())
                .set(GRANT_SOURCE.UPDATED_AT, now())
                .execute();
        for (SourceRule rule : rules) {
            fixture.dsl()
                    .insertInto(GRANT_SOURCE_RULE)
                    .set(GRANT_SOURCE_RULE.SOURCE_ID, id)
                    .set(GRANT_SOURCE_RULE.SUBJECT, rule.subject())
                    .set(GRANT_SOURCE_RULE.MAX_PER_GRANT, rule.maxPerGrant())
                    .set(GRANT_SOURCE_RULE.MAX_PER_DAY, rule.maxPerDay())
                    .set(GRANT_SOURCE_RULE.APPROVAL_ABOVE, rule.approvalAbove())
                    .execute();
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
