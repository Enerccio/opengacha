package org.opengacha.gacha;

import static org.opengacha.persistence.jooq.Tables.ACQUISITION;
import static org.opengacha.persistence.jooq.Tables.PITY_COUNTER;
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
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.wallet.DebtBlock;
import org.opengacha.wallet.FundingShare;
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

    /**
     * @param rolls the randomness of rolls, and nothing else, so that a batch draws exactly what
     *     the pure engine would: SecureRandom-backed in production
     * @param ids the randomness of pull and batch IDs
     */
    public Gacha(Clock clock, RandomSource rolls, RandomSource ids, Banners banners, Wallet wallet, Inventory inventory) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.rolls = Objects.requireNonNull(rolls, "rolls");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.banners = Objects.requireNonNull(banners, "banners");
        this.wallet = Objects.requireNonNull(wallet, "wallet");
        this.inventory = Objects.requireNonNull(inventory, "inventory");
    }

    public PullBatch pull(PlayerTransaction tx, BannerId bannerId, int count) {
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

        UUID batchId = UuidV7.next(clock, ids);
        List<Payment> payments = pay(tx, pricing, count, new SourceRef("batch:" + batchId));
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
        BatchResult result = PullRunner.run(setup, before, fundingPerPull, rolls, null);

        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        Set<PityPoolId> pools = new LinkedHashSet<>();
        List<PullResult> pulls = new ArrayList<>();
        for (int i = 0; i < result.pulls().size(); i++) {
            PullRecord record = result.pulls().get(i);
            record.flatten().forEach(r -> pools.add(r.event().pityPool()));
            pulls.add(save(tx, banner, batchId, i, null, record, paymentPerPull.get(i), at));
        }
        for (PityPoolId pool : pools) {
            savePity(dsl, player, pool, result.states().get(pool), at);
        }
        return new PullBatch(batchId, bannerId, banner.rates().ref(), banner.bindingId(), payments, pulls, now);
    }

    /**
     * Pays for {@code count} pulls: as many as possible with the first cost option, then the next.
     * Nothing is spent unless all pulls can be paid.
     */
    private List<Payment> pay(PlayerTransaction tx, PullPricing pricing, int count, SourceRef ref) {
        int remaining = count;
        Map<BannerTypeDef.PullCost, Integer> plan = new LinkedHashMap<>();
        for (BannerTypeDef.PullCost option : pricing.cost()) {
            if (remaining == 0) {
                break;
            }
            long affordable = wallet.spendable(tx.dsl(), tx.playerId(), option.currency()).value() / option.amount();
            int pulls = (int) Math.min(remaining, affordable);
            if (pulls > 0) {
                plan.put(option, pulls);
                remaining -= pulls;
            }
        }
        if (remaining > 0) {
            BannerTypeDef.PullCost last = pricing.cost().getLast();
            int onLast = plan.getOrDefault(last, 0) + remaining;
            throw new DomainException(new DomainError.InsufficientFunds(last.currency(),
                    new Amount(Math.multiplyExact(onLast, last.amount())),
                    wallet.spendable(tx.dsl(), tx.playerId(), last.currency())));
        }
        List<Payment> payments = new ArrayList<>();
        plan.forEach((option, pulls) -> {
            Amount perPull = new Amount(option.amount());
            SpendResult spend = wallet.spend(tx, Spend.of(option.currency(), Math.multiplyExact(pulls, option.amount()),
                    SourceType.PULL, ref));
            payments.add(new Payment(option.currency(), perPull, pulls, spend));
        });
        return payments;
    }

    private PullResult save(PlayerTransaction tx, BannerView banner, UUID batchId, int index, @Nullable UUID parent,
            PullRecord record, Payment payment, OffsetDateTime at) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        var event = record.event();
        var roll = event.result();
        UUID pullId = UuidV7.next(clock, ids);
        SourceRef ref = new SourceRef("pull:" + pullId);

        ItemAcquired acquisition = inventory.acquirable(dsl, roll.item())
                ? inventory.acquire(tx, roll.item(), SourceType.PULL, ref)
                : null;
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
        dsl.insertInto(PULL)
                .set(PULL.PULL_ID, pullId)
                .set(PULL.BATCH_ID, batchId)
                .set(PULL.PARENT_PULL_ID, parent)
                .set(PULL.INDEX_IN_BATCH, index)
                .set(PULL.PLAYER_ID, player.value())
                .set(PULL.REGION_ID, (short) player.region().value())
                .set(PULL.BANNER_ID, banner.banner().value())
                .set(PULL.BINDING_ID, banner.bindingId())
                .set(PULL.ROLL_KIND, event.kind().name())
                .set(PULL.DEPTH, event.depth())
                .set(PULL.RATE_TABLE_ID, event.table().value())
                .set(PULL.RATE_TABLE_VERSION, event.tableVersion())
                .set(PULL.RATE_TABLE_HASH, banner.rates().hash())
                .set(PULL.PITY_POOL_ID, event.pityPool().value())
                .set(PULL.ITEM_ID, roll.item().value())
                .set(PULL.CATEGORY_ID, roll.category().value())
                .set(PULL.RARITY, (short) roll.rarity())
                .set(PULL.FEATURED, roll.featured())
                .set(PULL.BRANCH_PATH, roll.branchPath().toArray(String[]::new))
                .set(PULL.PITY_TRIGGERED, roll.pityTriggered().name())
                .set(PULL.GUARANTEES_USED, roll.guaranteesUsed().stream().map(CounterKey::value).toArray(String[]::new))
                .set(PULL.PITY_BEFORE, format(record.pityBefore()))
                .set(PULL.PITY_AFTER, format(record.pityAfter()))
                .set(PULL.COST_CURRENCY_ID, main ? payment.currency().value() : null)
                .set(PULL.COST_AMOUNT, main ? payment.perPull().value() : null)
                .set(PULL.FUNDED_PAID, main ? paid : 0L)
                .set(PULL.FUNDED_FREE, main ? free : 0L)
                .set(PULL.FUNDING, event.fundedBy().stream().map(f -> f.source() + "=" + f.amount()).collect(Collectors.joining(",")))
                .set(PULL.ACQUISITION_ID, acquisition == null ? null : acquisition.acquisitionId())
                .set(PULL.CREATED_AT, at)
                .execute();

        List<RewardGrant> rewards = rewards(tx, pullId, record.grants(), ref);
        List<PullResult> secondary = new ArrayList<>();
        for (PullRecord child : record.secondary()) {
            secondary.add(save(tx, banner, batchId, index, pullId, child, payment, at));
        }
        return new PullResult(pullId, parent, event.kind(), event.depth(), roll.item(), roll.category(), roll.rarity(),
                roll.featured(), roll.pityTriggered(), acquisition, rewards, secondary);
    }

    /** Grants the roll's rule rewards: currency as FREE PULL_REWARD lots, items through acquisition. */
    private List<RewardGrant> rewards(PlayerTransaction tx, UUID pullId, List<Grant> grants, SourceRef ref) {
        List<RewardGrant> rewards = new ArrayList<>();
        Map<CurrencyId, Long> currencies = new LinkedHashMap<>();
        int line = 0;
        for (Grant grant : grants) {
            String rule = grant.source().ruleSet() + " v" + grant.source().version() + " " + grant.source().group()
                    + "#" + grant.source().rule();
            var insert = tx.dsl().insertInto(PULL_REWARD)
                    .set(PULL_REWARD.PULL_ID, pullId)
                    .set(PULL_REWARD.LINE_NO, ++line)
                    .set(PULL_REWARD.RULE_REF, rule);
            switch (grant) {
                case Grant.CurrencyGrant c -> {
                    insert.set(PULL_REWARD.CURRENCY_ID, c.currency().value()).set(PULL_REWARD.AMOUNT, c.amount().value()).execute();
                    currencies.merge(c.currency(), c.amount().value(), Math::addExact);
                    rewards.add(new RewardGrant(rule, c.currency(), null, c.amount().value()));
                }
                case Grant.ItemGrant i -> {
                    insert.set(PULL_REWARD.ITEM_ID, i.item().value()).set(PULL_REWARD.AMOUNT, (long) i.count()).execute();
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
