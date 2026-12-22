package org.opengacha.gacha;

import static org.opengacha.persistence.jooq.Tables.ACQUISITION;
import static org.opengacha.persistence.jooq.Tables.PITY_COUNTER;
import static org.opengacha.persistence.jooq.Tables.PITY_TARGET;
import static org.opengacha.persistence.jooq.Tables.PULL;
import static org.opengacha.persistence.jooq.Tables.PULL_REWARD;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.catalog.BannerView;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.PullPricing;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.common.value.Amount;
import org.opengacha.config.BannerTypeDef;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.engine.PityState;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.RollKind;
import org.opengacha.engine.rules.Grant;
import org.opengacha.engine.run.BatchResult;
import org.opengacha.engine.run.PityStates;
import org.opengacha.engine.run.PullRecord;
import org.opengacha.engine.run.PullRunner;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.table.RateTable;
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.PullRewardRecord;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.MoneyEstimate;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.wallet.DebtBlock;
import org.opengacha.wallet.FundingShare;
import org.opengacha.wallet.Restriction;
import org.opengacha.wallet.Spend;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.SpendResult;
import org.opengacha.wallet.Wallet;

/**
 * The pull transaction (design §10). One call, in the caller's transaction under the player's
 * lock, does everything a pull request does, or nothing:
 *
 * <ol>
 *   <li>resolves the banner for the player's region now, with its bound, published rate table;
 *   <li>pays for every pull, using the banner type's cost options in order (tickets before
 *       premium currency), each spend in its currency's spend order, and attributes the funding
 *       per pull;
 *   <li>runs the pure engine for the batch: rolls, reward rules, secondary rolls;
 *   <li>grants rule rewards ({@code PULL_REWARD}) and acquires every rolled item ({@code PULL});
 *   <li>saves the pity counters and writes one pull history row per roll.
 * </ol>
 *
 * <p>Idempotency is the caller's: run it inside {@code IdempotencyStore.execute} with the
 * request's key, so a retry returns the stored response instead of pulling again.
 */
public final class Gacha {

    private final Clock clock;
    private final RandomSource rolls;
    private final RandomSource ids;
    private final Banners banners;
    private final Wallet wallet;
    private final Inventory inventory;
    private final PlayerPolicies policies;

    /**
     * @param rolls the randomness of rolls, and nothing else, so that a batch draws exactly what
     *     the pure engine would: SecureRandom-backed in production
     * @param ids the randomness of pull and batch IDs
     * @param policies what the player may pay with, and what prices are worth in money
     */
    public Gacha(Clock clock, RandomSource rolls, RandomSource ids, Banners banners, Wallet wallet, Inventory inventory,
            PlayerPolicies policies) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.rolls = Objects.requireNonNull(rolls, "rolls");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.banners = Objects.requireNonNull(banners, "banners");
        this.wallet = Objects.requireNonNull(wallet, "wallet");
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.policies = Objects.requireNonNull(policies, "policies");
    }

    public PullBatch pull(PlayerTransaction tx, BannerId bannerId, int count) {
        return pull(tx, bannerId, count, MoneyContext.UNKNOWN);
    }

    /**
     * @param money how the player buys currency, for the money estimate that is stored with each pull
     * @throws DomainException with {@link DomainError.Restricted} if only paid currency could pay and
     *     the player's policy, or their own choice, does not allow it
     */
    public PullBatch pull(PlayerTransaction tx, BannerId bannerId, int count, MoneyContext money) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        wallet.requireNoDebt(tx, DebtBlock.PULL);
        Instant now = clock.instant();
        BannerView banner = banners.view(dsl, bannerId, player.region(), now)
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("banner", bannerId.value())));
        if (!banner.available()) {
            throw new DomainException(new DomainError.Conflict("Banner " + bannerId + " is not open"
                    + (banner.paused() ? " (paused)" : " (" + banner.status().name().toLowerCase(java.util.Locale.ROOT) + ")")));
        }
        PullPricing pricing = banners.pricing(dsl, banner.type())
                .filter(p -> !p.cost().isEmpty())
                .orElseThrow(() -> new DomainException(new DomainError.Conflict("Banner " + bannerId + " has no pull cost")));
        if (!pricing.pullCounts().contains(count)) {
            throw new DomainException(new DomainError.Validation("count", "must be one of " + pricing.pullCounts()));
        }

        PlayerTerms terms = policies.terms(dsl, player, money);
        UUID batchId = UuidV7.next(clock, ids);
        List<Payment> payments = pay(tx, pricing, terms, count, new SourceRef("batch:" + batchId));
        List<List<Funding>> fundingPerPull = new ArrayList<>();
        List<Payment> paymentPerPull = new ArrayList<>();
        for (Payment payment : payments) {
            for (List<FundingShare> shares : payment.spend().split(Collections.nCopies(payment.pulls(), payment.perPull()))) {
                fundingPerPull.add(shares.stream().map(share -> new Funding(share.source(), share.amount())).toList());
                paymentPerPull.add(payment);
            }
        }

        ConfiguredTable rates = banner.rates().table();
        PullSetup setup = new PullSetup(banner.context(), rates.table(), rates.rules(), banner.rates().catalog());
        PityStates before = pity(dsl, player);
        ItemId target = target(dsl, player, rates.table());
        BatchResult result = PullRunner.run(setup, before, fundingPerPull, rolls, target);

        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        Set<PityPoolId> pools = new LinkedHashSet<>();
        List<PullResult> pulls = new ArrayList<>();
        Rows rows = new Rows(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (int i = 0; i < result.pulls().size(); i++) {
            PullRecord record = result.pulls().get(i);
            record.flatten().forEach(r -> pools.add(r.event().pityPool()));
            pulls.add(save(tx, banner, terms, batchId, i, null, record, target, paymentPerPull.get(i), at, rows));
        }
        dsl.batchInsert(rows.pulls()).execute(); // parents come before their children
        dsl.batchInsert(rows.rewards()).execute();
        Events.record(dsl, rows.events());
        for (PityPoolId pool : pools) {
            savePity(dsl, player, pool, result.states().get(pool), at);
        }
        PullBatch batch = new PullBatch(batchId, bannerId, banner.rates().ref(), banner.bindingId(), target, payments, pulls, now);
        record(tx, batch);
        return batch;
    }

    private static void record(PlayerTransaction tx, PullBatch batch) {
        List<Map<String, Object>> rolls = new ArrayList<>();
        batch.pulls().forEach(pull -> describe(pull, rolls));
        Events.of(batch.at(), "pulls_made").player(tx).ref(batch.batchId())
                .with("banner", batch.banner())
                .with("rate_table", batch.rates().id())
                .with("rate_table_version", batch.rates().version())
                .with("binding_id", batch.bindingId())
                .with("target", batch.target())
                .with("cost", batch.payments().stream().map(payment -> Events.map("currency", payment.currency(), "pulls", payment.pulls(),
                        "paid", payment.spend().paid(), "free", payment.spend().free())).toList())
                .with("pulls", rolls).record(tx.dsl());
    }

    /** The pull, then the secondary rolls it caused. */
    private static void describe(PullResult pull, List<Map<String, Object>> into) {
        into.add(Events.map("pull_id", pull.pullId(), "parent_pull_id", pull.parentPullId(), "kind", pull.kind(), "item", pull.item(),
                "rarity", pull.rarity(), "featured", pull.featured(), "pity", pull.pityTriggered(),
                "outcome", pull.acquisition() == null ? null : pull.acquisition().outcome()));
        pull.secondary().forEach(child -> describe(child, into));
    }

    /**
     * Pays for {@code count} pulls: as many as possible with the first cost option, then the next.
     * Nothing is spent unless all pulls can be paid.
     */
    private List<Payment> pay(PlayerTransaction tx, PullPricing pricing, PlayerTerms terms, int count, SourceRef ref) {
        Restriction restriction = terms.paidRandomRewards() ? Restriction.ANY : Restriction.FREE_ONLY;
        Map<BannerTypeDef.PullCost, Integer> plan = plan(tx, pricing, count, restriction);
        int remaining = count - plan.values().stream().mapToInt(Integer::intValue).sum();
        if (remaining > 0 && restriction == Restriction.FREE_ONLY
                && plan(tx, pricing, count, Restriction.ANY).values().stream().mapToInt(Integer::intValue).sum() == count) {
            throw new DomainException(new DomainError.Restricted("paid_random_rewards", terms.optedOut()
                    ? "You switched off pulls with paid currency" : "Pulls with paid currency are not allowed for this account"));
        }
        if (remaining > 0) {
            BannerTypeDef.PullCost last = pricing.cost().getLast();
            int onLast = plan.getOrDefault(last, 0) + remaining;
            throw new DomainException(new DomainError.InsufficientFunds(last.currency(),
                    new Amount(Math.multiplyExact(onLast, last.amount())),
                    wallet.spendable(tx.dsl(), tx.playerId(), last.currency(), restriction)));
        }
        List<Payment> payments = new ArrayList<>();
        plan.forEach((option, pulls) -> {
            Amount perPull = new Amount(option.amount());
            long total = Math.multiplyExact(pulls, option.amount());
            SpendResult spend = wallet.spend(tx, Spend.of(option.currency(), total, SourceType.PULL, ref).only(restriction));
            payments.add(new Payment(option.currency(), perPull, pulls, spend, terms.shown(option.currency(), total)));
        });
        return payments;
    }

    /** How many pulls each cost option pays for, in order; fewer than {@code count} in all if the player can't afford them. */
    private Map<BannerTypeDef.PullCost, Integer> plan(PlayerTransaction tx, PullPricing pricing, int count, Restriction restriction) {
        int remaining = count;
        Map<BannerTypeDef.PullCost, Integer> plan = new LinkedHashMap<>();
        for (BannerTypeDef.PullCost option : pricing.cost()) {
            long affordable = wallet.spendable(tx.dsl(), tx.playerId(), option.currency(), restriction).value() / option.amount();
            int pulls = (int) Math.min(remaining, affordable);
            if (pulls > 0) {
                plan.put(option, pulls);
                remaining -= pulls;
            }
        }
        return plan;
    }

    /** What a batch writes at its end, in one go each: nothing reads it before. */
    private record Rows(List<org.opengacha.persistence.jooq.tables.records.PullRecord> pulls, List<PullRewardRecord> rewards, List<Events> events) {}

    private PullResult save(PlayerTransaction tx, BannerView banner, PlayerTerms terms, UUID batchId, int index, @Nullable UUID parent,
            PullRecord record, @Nullable ItemId target, Payment payment, OffsetDateTime at, Rows rows) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        var event = record.event();
        var roll = event.result();
        UUID pullId = UuidV7.next(clock, ids);
        SourceRef ref = new SourceRef("pull:" + pullId);

        ItemAcquired acquisition = inventory.acquireIfKept(tx, roll.item(), SourceType.PULL, ref, rows.events()::add);
        boolean main = event.kind() == RollKind.MAIN;
        long paid = 0;
        long free = 0;
        for (Funding funding : event.fundedBy()) {
            if (funding.source().value().endsWith("_paid")) {
                paid += funding.amount().value();
            } else {
                free += funding.amount().value();
            }
        }
        MoneyEstimate estimate = main ? terms.estimate(payment.currency(), payment.perPull().value()).orElse(null) : null;
        var row = dsl.newRecord(PULL);
        row.set(PULL.PULL_ID, pullId);
        row.set(PULL.BATCH_ID, batchId);
        row.set(PULL.PARENT_PULL_ID, parent);
        row.set(PULL.INDEX_IN_BATCH, index);
        row.set(PULL.PLAYER_ID, player.value());
        row.set(PULL.REGION_ID, (short) player.region().value());
        row.set(PULL.BANNER_ID, banner.banner().value());
        row.set(PULL.BINDING_ID, banner.bindingId());
        row.set(PULL.ROLL_KIND, event.kind().name());
        row.set(PULL.DEPTH, event.depth());
        row.set(PULL.RATE_TABLE_ID, event.table().value());
        row.set(PULL.RATE_TABLE_VERSION, event.tableVersion());
        row.set(PULL.RATE_TABLE_HASH, banner.rates().hash());
        row.set(PULL.PITY_POOL_ID, event.pityPool().value());
        row.set(PULL.ITEM_ID, roll.item().value());
        row.set(PULL.CATEGORY_ID, roll.category().value());
        row.set(PULL.RARITY, (short) roll.rarity());
        row.set(PULL.FEATURED, roll.featured());
        row.set(PULL.BRANCH_PATH, roll.branchPath().toArray(String[]::new));
        row.set(PULL.PITY_TRIGGERED, roll.pityTriggered().name());
        row.set(PULL.GUARANTEES_USED, roll.guaranteesUsed().stream().map(CounterKey::value).toArray(String[]::new));
        row.set(PULL.TARGET_ITEM_ID, target == null ? null : target.value());
        row.set(PULL.PITY_BEFORE, format(record.pityBefore()));
        row.set(PULL.PITY_AFTER, format(record.pityAfter()));
        row.set(PULL.COST_CURRENCY_ID, main ? payment.currency().value() : null);
        row.set(PULL.COST_AMOUNT, main ? payment.perPull().value() : null);
        row.set(PULL.FUNDED_PAID, main ? paid : 0L);
        row.set(PULL.FUNDED_FREE, main ? free : 0L);
        row.set(PULL.FUNDING, event.fundedBy().stream().map(f -> f.source() + "=" + f.amount()).collect(Collectors.joining(",")));
        row.set(PULL.ESTIMATE_MINOR, estimate == null ? null : estimate.money().minorUnits());
        row.set(PULL.ESTIMATE_CURRENCY, estimate == null ? null : estimate.money().currency().getCurrencyCode());
        row.set(PULL.ESTIMATE_METHOD, estimate == null ? null : estimate.method().name());
        row.set(PULL.PRICE_CATALOG_VERSION, estimate == null ? null : estimate.priceCatalogVersion());
        row.set(PULL.ESTIMATE_SHOWN, estimate == null ? null : terms.showsEstimates());
        row.set(PULL.ACQUISITION_ID, acquisition == null ? null : acquisition.acquisitionId());
        row.set(PULL.CREATED_AT, at);
        rows.pulls().add(row);

        List<RewardGrant> rewards = rewards(tx, pullId, record.grants(), ref, rows);
        List<PullResult> secondary = new ArrayList<>();
        for (PullRecord child : record.secondary()) {
            secondary.add(save(tx, banner, terms, batchId, index, pullId, child, null, payment, at, rows));
        }
        return new PullResult(pullId, parent, event.kind(), event.depth(), roll.item(), roll.category(), roll.rarity(),
                roll.featured(), roll.pityTriggered(), acquisition, rewards, secondary);
    }

    /** Grants the roll's rule rewards: currency as FREE PULL_REWARD lots, items through acquisition. */
    private List<RewardGrant> rewards(PlayerTransaction tx, UUID pullId, List<Grant> grants, SourceRef ref, Rows rows) {
        List<RewardGrant> rewards = new ArrayList<>();
        Map<CurrencyId, Long> currencies = new LinkedHashMap<>();
        int line = 0;
        for (Grant grant : grants) {
            String rule = grant.source().ruleSet() + " v" + grant.source().version() + " " + grant.source().group()
                    + "#" + grant.source().rule();
            PullRewardRecord row = tx.dsl().newRecord(PULL_REWARD);
            row.setPullId(pullId);
            row.setLineNo(++line);
            row.setRuleRef(rule);
            rows.rewards().add(row);
            switch (grant) {
                case Grant.CurrencyGrant c -> {
                    row.setCurrencyId(c.currency().value());
                    row.setAmount(c.amount().value());
                    currencies.merge(c.currency(), c.amount().value(), Math::addExact);
                    rewards.add(new RewardGrant(rule, c.currency(), null, c.amount().value()));
                }
                case Grant.ItemGrant i -> {
                    row.setItemId(i.item().value());
                    row.setAmount((long) i.count());
                    for (int copy = 0; copy < i.count(); copy++) {
                        inventory.acquire(tx, i.item(), SourceType.PULL_REWARD, ref);
                    }
                    rewards.add(new RewardGrant(rule, null, i.item(), i.count()));
                }
            }
        }
        currencies.forEach((currency, amount) ->
                wallet.grant(tx, org.opengacha.wallet.Grant.free(currency, amount, SourceType.PULL_REWARD, ref)));
        return rewards;
    }

    // ---------------------------------------------------------------- pity

    /** The player's pity counters in every pool. */
    public PityStates pity(DSLContext dsl, PlayerId player) {
        Map<PityPoolId, Map<CounterKey, Integer>> pools = new HashMap<>();
        dsl.selectFrom(PITY_COUNTER).where(PITY_COUNTER.PLAYER_ID.eq(player.value())).forEach(row ->
                pools.computeIfAbsent(new PityPoolId(row.getPityPoolId()), key -> new HashMap<>())
                        .put(new CounterKey(row.getCounterKey()), row.getValue()));
        Map<PityPoolId, PityState> states = new HashMap<>();
        pools.forEach((pool, values) -> states.put(pool, new PityState(values)));
        return new PityStates(states);
    }

    /** What the player may aim at on a banner that is open to them, and what they do aim at. */
    public BannerTarget target(DSLContext dsl, PlayerId player, BannerId banner) {
        return describe(dsl, player, banner, table(dsl, player, banner));
    }

    /**
     * Chooses what the player aims at, or null for nothing. A new target starts without points:
     * those of the old one would otherwise count for an item they were not collected for.
     */
    public BannerTarget chooseTarget(PlayerTransaction tx, BannerId banner, @Nullable ItemId target) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        RateTable table = table(dsl, player, banner);
        if (table.targeted().isEmpty()) {
            throw new DomainException(new DomainError.Conflict("Banner " + banner + " has no targets to choose"));
        }
        if (target != null && !table.targetableItems().contains(target)) {
            throw new DomainException(new DomainError.Validation("item", "must be one of " + table.targetableItems()));
        }
        String pool = table.pityPool().value();
        String before = dsl.select(PITY_TARGET.ITEM_ID).from(PITY_TARGET)
                .where(PITY_TARGET.PLAYER_ID.eq(player.value()), PITY_TARGET.PITY_POOL_ID.eq(pool)).fetchOne(PITY_TARGET.ITEM_ID);
        String after = target == null ? null : target.value();
        if (!Objects.equals(before, after)) {
            OffsetDateTime at = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
            dsl.insertInto(PITY_TARGET)
                    .set(PITY_TARGET.PLAYER_ID, player.value())
                    .set(PITY_TARGET.REGION_ID, (short) player.region().value())
                    .set(PITY_TARGET.PITY_POOL_ID, pool)
                    .set(PITY_TARGET.ITEM_ID, after)
                    .set(PITY_TARGET.UPDATED_AT, at)
                    .onConflict(PITY_TARGET.PLAYER_ID, PITY_TARGET.PITY_POOL_ID).doUpdate()
                    .set(PITY_TARGET.ITEM_ID, after)
                    .set(PITY_TARGET.UPDATED_AT, at)
                    .execute();
            dsl.deleteFrom(PITY_COUNTER).where(PITY_COUNTER.PLAYER_ID.eq(player.value()), PITY_COUNTER.PITY_POOL_ID.eq(pool),
                    PITY_COUNTER.COUNTER_KEY.in(table.targeted().stream().map(targeted -> targeted.points().value()).toList())).execute();
            Events.of(clock, "target_chosen").player(tx).with("banner", banner).with("pity_pool", pool).with("item", after).record(dsl);
        }
        return describe(dsl, player, banner, table);
    }

    private BannerTarget describe(DSLContext dsl, PlayerId player, BannerId banner, RateTable table) {
        PityState state = pity(dsl, player).get(table.pityPool());
        return new BannerTarget(banner, target(dsl, player, table), table.targeted().stream().map(targeted -> new BannerTarget.Choice(
                List.copyOf(targeted.inner().featuredItems()), state.get(targeted.points()), targeted.pointsToGuarantee())).toList());
    }

    private RateTable table(DSLContext dsl, PlayerId player, BannerId banner) {
        return banners.view(dsl, banner, player.region(), clock.instant()).filter(BannerView::available).map(view -> view.rates().table().table())
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("open banner", banner.value())));
    }

    /** The player's target if this table offers it. One chosen on an earlier banner of the pool may not be there any more. */
    private static @Nullable ItemId target(DSLContext dsl, PlayerId player, RateTable table) {
        if (table.targeted().isEmpty()) {
            return null;
        }
        String item = dsl.select(PITY_TARGET.ITEM_ID).from(PITY_TARGET)
                .where(PITY_TARGET.PLAYER_ID.eq(player.value()), PITY_TARGET.PITY_POOL_ID.eq(table.pityPool().value())).fetchOne(PITY_TARGET.ITEM_ID);
        return item != null && table.targetableItems().contains(new ItemId(item)) ? new ItemId(item) : null;
    }

    private static void savePity(DSLContext dsl, PlayerId player, PityPoolId pool, PityState state, OffsetDateTime at) {
        dsl.deleteFrom(PITY_COUNTER)
                .where(PITY_COUNTER.PLAYER_ID.eq(player.value()), PITY_COUNTER.PITY_POOL_ID.eq(pool.value()))
                .execute();
        state.values().forEach((key, value) -> dsl.insertInto(PITY_COUNTER)
                .set(PITY_COUNTER.PLAYER_ID, player.value())
                .set(PITY_COUNTER.REGION_ID, (short) player.region().value())
                .set(PITY_COUNTER.PITY_POOL_ID, pool.value())
                .set(PITY_COUNTER.COUNTER_KEY, key.value())
                .set(PITY_COUNTER.VALUE, value)
                .set(PITY_COUNTER.UPDATED_AT, at)
                .execute());
    }

    private static String format(PityState state) {
        Map<String, Integer> sorted = new TreeMap<>();
        state.values().forEach((key, value) -> sorted.put(key.value(), value));
        return sorted.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(","));
    }

    // ---------------------------------------------------------------- history

    /** The player's pulls, newest first, main and secondary. */
    public List<PullSummary> history(DSLContext dsl, PlayerId player, int limit) {
        return dsl.select(PULL.PULL_ID, PULL.BATCH_ID, PULL.PARENT_PULL_ID, PULL.BANNER_ID, PULL.ROLL_KIND, PULL.ITEM_ID,
                        PULL.RARITY, PULL.FEATURED, PULL.PITY_TRIGGERED, ACQUISITION.OUTCOME, PULL.CREATED_AT)
                .from(PULL).leftJoin(ACQUISITION).on(ACQUISITION.ACQUISITION_ID.eq(PULL.ACQUISITION_ID))
                .where(PULL.PLAYER_ID.eq(player.value()))
                .orderBy(PULL.CREATED_AT.desc(), PULL.BATCH_ID.desc(), PULL.INDEX_IN_BATCH.desc(), PULL.DEPTH.desc())
                .limit(limit)
                .fetch(row -> new PullSummary(row.value1(), row.value2(), row.value3(), new BannerId(row.value4()),
                        RollKind.valueOf(row.value5()), new ItemId(row.value6()), row.value7(), row.value8(),
                        PityTrigger.valueOf(row.value9()), row.value10(), row.value11().toInstant()));
    }
}
