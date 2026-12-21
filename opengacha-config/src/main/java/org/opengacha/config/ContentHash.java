package org.opengacha.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.Condition;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.Rule;
import org.opengacha.engine.rules.RuleGroup;
import org.opengacha.engine.table.Branch;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.FeaturedItem;
import org.opengacha.engine.table.Guarantee;
import org.opengacha.engine.table.OffRate;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.Pool;
import org.opengacha.engine.table.PoolEntry;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;
import org.opengacha.engine.table.WeightedPool;

/**
 * The SHA-256 of a rate table's canonical form. The canonical form is built from the resolved
 * model, not the YAML text, so formatting, comments, key order and how references were written
 * don't change it; anything that changes a roll or a reward does.
 *
 * <p>Order is kept where it matters to the engine (tiers, branches, featured items, pool entries,
 * rule groups and rules: the randomness contract and first-match rules depend on it) and sorted
 * where it doesn't (counters, resets, tags, condition sets). A table's hash covers its pinned
 * reward rules and, through their roll actions, every secondary table and its rules.
 */
public final class ContentHash {

    private ContentHash() {}

    public static String of(RateTable table, @Nullable RewardRuleSet rules) {
        return of(table, rules, LongRunRates.EXACT);
    }

    /** As {@link #of(RateTable, RewardRuleSet)}; the long-run method counts only when it isn't the default. */
    public static String of(RateTable table, @Nullable RewardRuleSet rules, LongRunRates longRunRates) {
        String canonical = canonical(table, rules);
        if (longRunRates != LongRunRates.EXACT) {
            canonical = canonical.substring(0, canonical.length() - 1) + ",\"long_run_rates\":" + str(longRunRates.yaml()) + "}";
        }
        return sha256(canonical);
    }

    public static String of(RewardRuleSet rules) {
        return sha256(canonical(rules));
    }

    /** The canonical form, as compact JSON. */
    public static String canonical(RateTable table, @Nullable RewardRuleSet rules) {
        return obj("type", str("rate_table"), "id", str(table.id().value()), "version", num(table.version()),
                "pity_pool", str(table.pityPool().value()),
                "counters", sorted(table.counters().stream().map(c -> c.value()).toList()),
                "tiers", arr(table.tiers().stream().map(ContentHash::tier).toList()),
                "reward_rules", rules == null ? "null" : canonical(rules));
    }

    public static String canonical(RewardRuleSet rules) {
        return obj("type", str("reward_rules"), "id", str(rules.id().value()), "version", num(rules.version()),
                "max_roll_depth", num(rules.maxRollDepth()),
                "groups", arr(rules.groups().stream().map(ContentHash::group).toList()));
    }

    private static String tier(Tier tier) {
        String base = switch (tier.base()) {
            case TierBase.Fixed fixed -> num(fixed.rate().value());
            case TierBase.Remainder remainder -> str("remainder");
        };
        return obj("rarity", num(tier.rarity()), "base", base, "pity", pity(tier.pity()),
                "resets", sorted(tier.resets().stream().map(c -> c.value()).toList()),
                "distribution", distribution(tier.distribution()));
    }

    private static String pity(@Nullable PityRule pity) {
        if (pity == null) {
            return "null";
        }
        String curve = switch (pity.curve()) {
            case PityCurve.None none -> obj("type", str("none"));
            case PityCurve.Linear linear -> obj("type", str("linear"), "start", num(linear.start()),
                    "step", num(linear.step().value()));
            case PityCurve.Table table -> obj("type", str("table"), "rates", arr(table.rates().entrySet().stream()
                    .map(e -> arr(List.of(num(e.getKey()), num(e.getValue().value())))).toList()));
        };
        return obj("counter", str(pity.counter().value()), "hard", pity.hard() == null ? "null" : num(pity.hard()),
                "curve", curve);
    }

    private static String distribution(Distribution distribution) {
        return switch (distribution) {
            case Distribution.Uniform uniform -> obj("strategy", str("uniform"), "pools", pools(uniform.pools()));
            case Distribution.Split split -> obj("strategy", str("split"), "prioritized", String.valueOf(split.prioritized()),
                    "branches", arr(split.branches().stream().map(ContentHash::branch).toList()));
            case Distribution.RateUp rateUp -> rateUp(rateUp);
            case Distribution.Targeted targeted -> obj("strategy", str("targeted"), "points", str(targeted.points().value()),
                    "to_guarantee", num(targeted.pointsToGuarantee()), "inner", rateUp(targeted.inner()));
        };
    }

    private static String branch(Branch branch) {
        return obj("id", str(branch.id().value()), "share", num(branch.share().value()),
                "guarantee", guarantee(branch.guarantee()), "then", distribution(branch.then()));
    }

    private static String rateUp(Distribution.RateUp rateUp) {
        OffRate offRate = rateUp.offRate();
        return obj("strategy", str("rate_up"), "featured_share", num(rateUp.featuredShare().value()),
                "guarantee", guarantee(rateUp.guarantee()),
                "featured", arr(rateUp.featured().stream().map(ContentHash::featured).toList()),
                "off_rate", offRate == null ? "null"
                        : obj("exclude_featured", String.valueOf(offRate.excludeFeatured()), "pools", pools(offRate.pools())));
    }

    private static String featured(FeaturedItem item) {
        return obj("item", str(item.item().value()), "category", str(item.category().value()), "weight", num(item.weight()));
    }

    private static String guarantee(@Nullable Guarantee guarantee) {
        return guarantee == null ? "null"
                : obj("counter", str(guarantee.counter().value()), "after_losses", num(guarantee.afterLosses()));
    }

    private static String pools(List<WeightedPool> pools) {
        return arr(pools.stream().map(p -> obj("weight", num(p.weight()), "pool", pool(p.pool()))).toList());
    }

    private static String pool(Pool pool) {
        return obj("id", str(pool.id().value()), "entries", arr(pool.entries().stream().map(ContentHash::entry).toList()));
    }

    private static String entry(PoolEntry entry) {
        return obj("item", str(entry.item().value()), "category", str(entry.category().value()), "weight", num(entry.weight()));
    }

    private static String group(RuleGroup group) {
        return obj("id", str(group.id()), "match", str(group.match().name().toLowerCase()),
                "rules", arr(group.rules().stream().map(ContentHash::rule).toList()));
    }

    private static String rule(Rule rule) {
        return obj("when", condition(rule.when()), "actions", arr(rule.actions().stream().map(ContentHash::action).toList()));
    }

    private static String action(Action action) {
        return switch (action) {
            case Action.GrantCurrency grant -> obj("grant_currency", obj("currency", str(grant.currency().value()),
                    "amount", num(grant.amount().value())));
            case Action.GrantItem grant -> obj("grant_item", obj("item", str(grant.item().value()), "count", num(grant.count())));
            case Action.Roll roll -> obj("roll", canonical(roll.table(), roll.rules()));
        };
    }

    private static String condition(Condition condition) {
        return switch (condition) {
            case Condition.BannerTag c -> obj("banner_tag", str(c.tag().value()));
            case Condition.Category c -> obj("category", str(c.category().value()));
            case Condition.Rarity c -> obj("rarity", obj("min", num(c.min()), "max", num(c.max())));
            case Condition.Item c -> obj("item", str(c.item().value()));
            case Condition.ItemTag c -> obj("item_tag", str(c.tag().value()));
            case Condition.Featured c -> obj("featured", "true");
            case Condition.PityTriggered c -> obj("pity_triggered",
                    sorted(c.triggers().stream().map(t -> t.name().toLowerCase()).toList()));
            case Condition.GuaranteeUsed c -> obj("guarantee_used", "true");
            case Condition.FundedBy c -> obj("funded_by", obj(c.match().name().toLowerCase(),
                    sorted(c.sources().stream().map(s -> s.value()).toList())));
            case Condition.All c -> obj("all", arr(c.conditions().stream().map(ContentHash::condition).toList()));
            case Condition.Any c -> obj("any", arr(c.conditions().stream().map(ContentHash::condition).toList()));
            case Condition.Not c -> obj("not", condition(c.condition()));
        };
    }

    private static String obj(String... keysAndValues) {
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < keysAndValues.length; i += 2) {
            if (i > 0) {
                out.append(',');
            }
            out.append(str(keysAndValues[i])).append(':').append(keysAndValues[i + 1]);
        }
        return out.append('}').toString();
    }

    private static String arr(List<String> values) {
        return "[" + String.join(",", values) + "]";
    }

    private static String sorted(List<String> values) {
        return arr(values.stream().sorted().map(ContentHash::str).toList());
    }

    private static String num(long value) {
        return Long.toString(value);
    }

    private static String str(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
