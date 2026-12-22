package org.opengacha.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.FundingSource;
import org.opengacha.common.id.Tag;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.Condition;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.Rule;
import org.opengacha.engine.rules.RuleGroup;

/**
 * Checks that need the whole bundle, beyond what {@link ConfigLoader} checks file by file
 * (design §7.6 rule 7). They are separate so that a single rate table can be loaded on its own,
 * as from a snapshot; the catalog runs them on import.
 *
 * <ul>
 *   <li>Every currency a reward rule grants is defined.
 *   <li>Every funding source a rule tests ({@code funded_by}) is one a currency can report.
 *   <li>Every currency a banner's rules can grant has a scope that fits the banner: a {@code tag}
 *       its pity pool carries, its {@code pool}, or the banner itself.
 * </ul>
 */
public final class BundleChecks {

    private BundleChecks() {}

    public static List<Problem> check(LoadedConfig config) {
        List<Problem> problems = new ArrayList<>();
        Set<String> sources = new java.util.TreeSet<>();
        config.currencies().values().forEach(currency -> sources.addAll(currency.fundingSources()));

        List<ConfiguredTable> tables = config.rateTables().values().stream()
                .sorted(Comparator.comparing((ConfiguredTable t) -> t.ref().id()).thenComparingInt(t -> t.ref().version()))
                .toList();
        for (ConfiguredTable table : tables) {
            if (table.rules() == null) {
                continue;
            }
            Usage usage = usage(table.rules());
            String path = "rate_table(" + table.ref() + ").reward_rules";
            for (CurrencyId currency : usage.currencies()) {
                if (!config.currencies().containsKey(currency)) {
                    problems.add(new Problem(table.location(), path, "grants unknown currency " + currency));
                }
            }
            for (FundingSource source : usage.sources()) {
                if (!sources.contains(source.value())) {
                    problems.add(new Problem(table.location(), path, "funded_by tests '" + source
                            + "', which no currency reports (known: " + String.join(", ", sources) + ")"));
                }
            }
        }

        for (BannerDef banner : config.banners().values().stream().sorted(Comparator.comparing(b -> b.id().value())).toList()) {
            BannerTypeDef type = config.bannerTypes().get(banner.type());
            PityPoolDef pool = type == null ? null : config.pityPools().get(type.pityPool());
            Set<VersionRef> refs = new LinkedHashSet<>();
            refs.add(banner.rateTable());
            banner.overlays().values().forEach(overlay -> {
                if (overlay.rateTable() != null) {
                    refs.add(overlay.rateTable());
                }
            });
            for (VersionRef ref : refs) {
                ConfiguredTable table = config.rateTables().get(ref);
                if (table == null || table.rules() == null || pool == null) {
                    continue;
                }
                for (CurrencyId id : usage(table.rules()).currencies()) {
                    CurrencyDef currency = config.currencies().get(id);
                    String misfit = currency == null ? null : misfit(currency.scope(), banner, pool);
                    if (misfit != null) {
                        problems.add(new Problem(banner.location(), "banner(" + banner.id() + ")",
                                "rate table " + ref + " grants " + id + ", " + misfit));
                    }
                }
            }
        }
        for (BannerTypeDef type : config.bannerTypes().values().stream()
                .sorted(Comparator.comparing(t -> t.id().value())).toList()) {
            for (BannerTypeDef.PullCost cost : type.cost()) {
                if (!config.currencies().containsKey(cost.currency())) {
                    problems.add(new Problem(type.location(), "banner_types." + type.id(), "costs unknown currency " + cost.currency()));
                }
            }
        }
        acquisition(config, problems);
        grantSources(config, problems);
        shops(config, problems);
        dropTypes(config, problems);
        return problems;
    }

    /**
     * Every item, currency and banner a shop names exists; a featured offer's banner has featured
     * items at the rarity it names; an offer never sells a currency for itself.
     */
    private static void shops(LoadedConfig config, List<Problem> problems) {
        for (ShopDef shop : config.shops().values().stream().sorted(Comparator.comparing(ShopDef::id)).toList()) {
            for (ShopDef.Offer offer : shop.offers()) {
                String path = "shop(" + shop.id() + ").offers(" + offer.id() + ")";
                java.util.function.Consumer<String> problem = message -> problems.add(new Problem(offer.location(), path, message));
                if (!config.currencies().containsKey(offer.price().currency())) {
                    problem.accept("costs unknown currency " + offer.price().currency());
                }
                switch (offer.goods()) {
                    case ShopDef.Goods.Item item -> {
                        if (!config.items().containsKey(item.item())) {
                            problem.accept("sells unknown item " + item.item());
                        }
                    }
                    case ShopDef.Goods.Currency currency -> {
                        if (!config.currencies().containsKey(currency.currency())) {
                            problem.accept("sells unknown currency " + currency.currency());
                        } else if (currency.currency().equals(offer.price().currency())) {
                            problem.accept("sells " + currency.currency() + " for itself");
                        }
                    }
                    case ShopDef.Goods.Featured featured -> {
                        BannerDef banner = config.banners().get(featured.banner());
                        if (banner == null) {
                            problem.accept("sells the featured items of unknown banner " + featured.banner());
                            break;
                        }
                        Set<VersionRef> refs = new LinkedHashSet<>();
                        refs.add(banner.rateTable());
                        banner.overlays().values().forEach(overlay -> {
                            if (overlay.rateTable() != null) {
                                refs.add(overlay.rateTable());
                            }
                        });
                        for (VersionRef ref : refs) {
                            ConfiguredTable table = config.rateTables().get(ref);
                            if (table != null && ShopDef.featured(table.table(), featured.rarity()).isEmpty()) {
                                problem.accept("banner " + featured.banner() + "'s rate table " + ref + " has no featured items"
                                        + (featured.rarity() == null ? "" : " at rarity " + featured.rarity()));
                            }
                        }
                    }
                }
                BannerId live = offer.available().whileBannerLive();
                if (live != null && !config.banners().containsKey(live)) {
                    problem.accept("is available while unknown banner " + live + " is live");
                }
            }
        }
    }

    /**
     * Every category that names acquisition rules has them, and they cover each of its items;
     * every currency they grant exists.
     */
    private static void acquisition(LoadedConfig config, List<Problem> problems) {
        for (CategoryDef category : config.categories().values().stream()
                .sorted(Comparator.comparing(c -> c.id().value())).toList()) {
            String ref = category.acquisition();
            if (ref == null) {
                continue;
            }
            AcquisitionRulesDef rules = config.acquisitionRules().get(ref);
            String path = "categories." + category.id();
            if (rules == null) {
                problems.add(new Problem(category.location(), path, "unknown acquisition rules " + ref));
                continue;
            }
            List<String> uncovered = config.items().values().stream()
                    .filter(item -> item.category().equals(category.id()))
                    .filter(item -> rules.ruleFor(item.id(), item.rarity()).isEmpty())
                    .map(item -> item.id() + " (rarity " + item.rarity() + ")")
                    .sorted()
                    .toList();
            if (!uncovered.isEmpty()) {
                problems.add(new Problem(rules.location(), "acquisition_rules." + rules.id(),
                        "has no rule for " + String.join(", ", uncovered)));
            }
        }
        for (AcquisitionRulesDef rules : config.acquisitionRules().values().stream()
                .sorted(Comparator.comparing(AcquisitionRulesDef::id)).toList()) {
            Set<CurrencyId> granted = new java.util.TreeSet<>(Comparator.comparing(CurrencyId::value));
            java.util.stream.Stream.concat(rules.byRarity().values().stream(), rules.overrides().values().stream())
                    .forEach(rule -> {
                        rule.onDuplicate().forEach(g -> granted.add(g.currency()));
                        rule.onMaxed().forEach(g -> granted.add(g.currency()));
                    });
            for (CurrencyId currency : granted) {
                if (!config.currencies().containsKey(currency)) {
                    problems.add(new Problem(rules.location(), "acquisition_rules." + rules.id(), "grants unknown currency " + currency));
                }
            }
        }
    }

    /** Currencies and items a grant source may grant exist. */
    private static void grantSources(LoadedConfig config, List<Problem> problems) {
        for (GrantSourceDef source : config.grantSources().values().stream()
                .sorted(Comparator.comparing(GrantSourceDef::id)).toList()) {
            for (String subject : source.allowed()) {
                String problem = null;
                if (subject.startsWith("item:")) {
                    String pattern = subject.substring(5);
                    if (!pattern.endsWith("*") && !config.items().containsKey(new org.opengacha.common.id.ItemId(pattern))) {
                        problem = "allows unknown item " + pattern;
                    }
                } else if (!config.currencies().containsKey(new CurrencyId(subject))) {
                    problem = "allows unknown currency " + subject;
                }
                if (problem != null) {
                    problems.add(new Problem(source.location(), "grant_sources." + source.id(), problem));
                }
            }
        }
    }

    /** Currencies and items in drops exist. */
    private static void dropTypes(LoadedConfig config, List<Problem> problems) {
        if (config.dropTypes() == null) {
            return;
        }
        for (DropTypesDef.DropType type : config.dropTypes().types()) {
            for (DropTypesDef.Loot loot : type.loot()) {
                for (RewardLineDef line : loot.rewards()) {
                    boolean known = line.currency() != null ? config.currencies().containsKey(line.currency()) : config.items().containsKey(line.item());
                    if (!known) {
                        problems.add(new Problem(config.dropTypes().location(), "drop_types." + type.id(),
                                "drops unknown " + (line.currency() != null ? "currency " + line.currency() : "item " + line.item())));
                    }
                }
            }
        }
    }

    private static @Nullable String misfit(CurrencyDef.Scope scope, BannerDef banner, PityPoolDef pool) {
        return switch (scope.type()) {
            case GLOBAL -> null;
            case TAG -> pool.tags().contains(new Tag(scope.ref())) ? null
                    : "which is scoped to tag " + scope.ref() + ", but the banner's pity pool " + pool.id() + " does not carry it";
            case POOL -> pool.id().value().equals(scope.ref()) ? null
                    : "which is scoped to pity pool " + scope.ref() + ", but the banner uses " + pool.id();
            case BANNER -> banner.id().value().equals(scope.ref()) ? null
                    : "which is scoped to banner " + scope.ref();
        };
    }

    private record Usage(Set<CurrencyId> currencies, Set<FundingSource> sources) {}

    /** Currencies granted and funding sources tested by a rule set and every rule set it rolls into. */
    private static Usage usage(RewardRuleSet rules) {
        Usage usage = new Usage(new LinkedHashSet<>(), new LinkedHashSet<>());
        collect(rules, usage, new IdentityHashMap<>());
        return usage;
    }

    private static void collect(RewardRuleSet rules, Usage usage, Map<RewardRuleSet, Boolean> seen) {
        if (seen.put(rules, Boolean.TRUE) != null) {
            return;
        }
        for (RuleGroup group : rules.groups()) {
            for (Rule rule : group.rules()) {
                sources(rule.when(), usage.sources());
                for (Action action : rule.actions()) {
                    switch (action) {
                        case Action.GrantCurrency grant -> usage.currencies().add(grant.currency());
                        case Action.GrantItem grant -> {}
                        case Action.Roll roll -> {
                            if (roll.rules() != null) {
                                collect(roll.rules(), usage, seen);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void sources(Condition condition, Set<FundingSource> out) {
        switch (condition) {
            case Condition.FundedBy funded -> out.addAll(funded.sources());
            case Condition.All all -> all.conditions().forEach(c -> sources(c, out));
            case Condition.Any any -> any.conditions().forEach(c -> sources(c, out));
            case Condition.Not not -> sources(not.condition(), out);
            default -> {}
        }
    }
}
