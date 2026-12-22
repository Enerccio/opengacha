package org.opengacha.designer.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.Tag;
import org.opengacha.common.value.Ppm;
import org.opengacha.config.AcquisitionRulesDef;
import org.opengacha.config.CategoryDef;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.CurrencyDef;
import org.opengacha.config.ItemDef;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.LongRunRates;
import org.opengacha.config.ShopDef;
import org.opengacha.config.disclosure.Disclosure;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.event.BannerContext;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;
import org.opengacha.simulator.ExactAnalysis;
import org.opengacha.simulator.ItemRate;
import org.opengacha.simulator.MonteCarlo;
import org.opengacha.simulator.MonteCarloReport;
import org.opengacha.simulator.SecondaryRate;

/** The figures of one rate table in one {@link Setting}, from the same code the server uses. */
public final class TableAnalysis {

    /** More than this takes too long to wait for in a browser. */
    public static final long MAX_SIMULATED_PULLS = 20_000_000;

    private static final int MOST_KEPT = 32;

    /** Exact odds take a second or more, and most edits leave most tables as they were. */
    private static final Map<Key, Disclosure> DISCLOSURES = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Disclosure> eldest) {
            return size() > MOST_KEPT;
        }
    });

    /** Everything the odds page depends on. */
    private record Key(RateTable table, @Nullable RewardRuleSet rules, LongRunRates rates, String hash, BannerContext context,
            List<Funding> funding, Map<ItemId, Set<Tag>> tags) {}

    private final LoadedConfig config;
    private final ConfiguredTable table;
    private final Setting setting;
    private final PullSetup setup;
    private final Disclosure disclosure;
    private @Nullable Income income;

    private record Income(Map<CurrencyId, Double> currencies, Map<ItemId, Double> items) {}

    /** An offer paid with currency that pulling gives. {@code pulls} is how many pulls pay for it. */
    public record Reach(ShopDef shop, ShopDef.Offer offer, int pulls, boolean featured) {}

    /** What an account gets back per pull on average, reward rules and duplicates together. */
    public record Profile(String name, Map<CurrencyId, Double> currencyPerPull) {}

    /** Pulls to the goal over many simulated players; {@code withSpark} stops at the spark offer. */
    public record Simulation(MonteCarloReport report, OptionalDouble mean, OptionalDouble meanWithSpark, OptionalInt spark) {}

    private TableAnalysis(LoadedConfig config, ConfiguredTable table, Setting setting) {
        this.config = config;
        this.table = table;
        this.setting = setting;
        this.setup = new PullSetup(setting.context(), table.table(), table.rules(), config.itemCatalog());
        Key key = new Key(table.table(), table.rules(), table.longRunRates(), table.hash(), setting.context(), setting.funding(), tags(config));
        Disclosure known = DISCLOSURES.get(key);
        this.disclosure = known != null ? known : Disclosure.of(table, setting.context(), config.itemCatalog(), setting.funding());
        DISCLOSURES.put(key, disclosure);
    }

    private static Map<ItemId, Set<Tag>> tags(LoadedConfig config) {
        Map<ItemId, Set<Tag>> tags = new HashMap<>();
        config.items().forEach((id, item) -> tags.put(id, item.tags()));
        return tags;
    }

    public static TableAnalysis of(LoadedConfig config, ConfiguredTable table, Setting setting) {
        return new TableAnalysis(config, table, setting);
    }

    /** Per pull; computed when first needed, since it takes as long as the odds page. */
    private Income income() {
        if (income != null) {
            return income;
        }
        Map<CurrencyId, Double> currencies = new HashMap<>();
        Map<ItemId, Double> items = new HashMap<>();
        if (table.longRunRates() == LongRunRates.EXACT) {
            ExactAnalysis exact = ExactAnalysis.of(setup, setting.funding(), null);
            currencies.putAll(exact.currencyPerPull());
            exact.itemRates().forEach(rate -> items.merge(rate.item(), rate.rate(), Double::sum));
            for (SecondaryRate secondary : exact.secondaryRates()) {
                secondary.items().forEach(rate -> items.merge(rate.item(), rate.rate(), Double::sum));
            }
            exact.itemGrantsPerPull().forEach((item, rate) -> items.merge(item, rate, Double::sum));
        } else {
            MonteCarloReport report = MonteCarlo.run(setup, setting.funding(), null, 500, 2_000, 1, result -> false);
            report.currencies().keySet().forEach(currency -> currencies.put(currency, report.currencyPerPull(currency)));
            report.items().keySet().forEach(item -> items.merge(item, report.itemRate(item), Double::sum));
            report.secondaryItems().keySet().forEach(item -> items.merge(item, report.secondaryItemRate(item), Double::sum));
        }
        income = new Income(currencies, items);
        return income;
    }

    public Setting setting() {
        return setting;
    }

    /** The odds page; the server shows the same one if it is set to the same funding. */
    public Disclosure disclosure() {
        return disclosure;
    }

    /** From reward rules, secondary rolls included. */
    public Map<CurrencyId, Double> currencyPerPull() {
        return sorted(income().currencies());
    }

    /** The top tier's featured items. */
    public Set<ItemId> featured() {
        return ShopDef.featured(table.table(), table.table().tiers().getFirst().rarity());
    }

    /** Every offer of the newest shop versions that is paid with currency pulling gives, cheapest first. */
    public List<Reach> offers() {
        Map<String, ShopDef> newest = new HashMap<>();
        config.shops().values().forEach(shop -> newest.merge(shop.id(), shop, (a, b) -> a.version() > b.version() ? a : b));
        List<Reach> offers = new ArrayList<>();
        for (ShopDef shop : newest.values()) {
            for (ShopDef.Offer offer : shop.offers()) {
                double perPull = income().currencies().getOrDefault(offer.price().currency(), 0.0);
                if (perPull <= 0) {
                    continue;
                }
                boolean featured = switch (offer.goods()) {
                    case ShopDef.Goods.Item item -> featured().contains(item.item());
                    case ShopDef.Goods.Featured any -> any.banner().equals(setting.banner())
                            && !featured().isEmpty()
                            && (any.rarity() == null || any.rarity() == table.table().tiers().getFirst().rarity());
                    case ShopDef.Goods.Currency ignored -> false;
                };
                // a hair below, so that 200 at exactly 1 per pull is 200 pulls and not 201
                offers.add(new Reach(shop, offer, (int) Math.min(Integer.MAX_VALUE, Math.ceil(offer.price().amount() / perPull - 1e-6)), featured));
            }
        }
        offers.sort(Comparator.comparingInt(Reach::pulls));
        return offers;
    }

    /** After how many pulls a shop sells the featured item for what those pulls gave. */
    public OptionalInt spark() {
        return offers().stream().filter(Reach::featured).mapToInt(Reach::pulls).min();
    }

    /** What pulling gives back to a new account, one that owns everything once, and one with everything maxed. */
    public List<Profile> profiles() {
        Map<CurrencyId, Double> owned = new HashMap<>(income().currencies());
        Map<CurrencyId, Double> maxed = new HashMap<>(income().currencies());
        income().items().forEach((id, rate) -> {
            AcquisitionRulesDef.Rule rule = rule(id);
            boolean kept = rule.maxCopies() == null || rule.maxCopies() > 1;
            (kept ? rule.onDuplicate() : rule.onMaxed()).forEach(grant -> owned.merge(grant.currency(), rate * grant.amount(), Double::sum));
            (rule.maxCopies() == null ? rule.onDuplicate() : rule.onMaxed())
                    .forEach(grant -> maxed.merge(grant.currency(), rate * grant.amount(), Double::sum));
        });
        return List.of(new Profile("Owns nothing yet", currencyPerPull()), new Profile("Owns one of everything", sorted(owned)),
                new Profile("Owns the most of everything", sorted(maxed)));
    }

    private static Map<CurrencyId, Double> sorted(Map<CurrencyId, Double> values) {
        Map<CurrencyId, Double> sorted = new TreeMap<>(Comparator.comparing(CurrencyId::value));
        sorted.putAll(values);
        return sorted;
    }

    private AcquisitionRulesDef.Rule rule(ItemId id) {
        ItemDef item = config.items().get(id);
        CategoryDef category = item == null ? null : config.categories().get(item.category());
        AcquisitionRulesDef rules = category == null || category.acquisition() == null ? null
                : config.acquisitionRules().get(category.acquisition());
        return rules == null ? AcquisitionRulesDef.Rule.UNLIMITED : rules.ruleFor(id, item.rarity()).orElse(AcquisitionRulesDef.Rule.UNLIMITED);
    }

    /**
     * Simulates players pulling until long after they should have it.
     *
     * @param wanted the item they are after; null for any featured item of the top tier
     */
    public Simulation simulate(@Nullable ItemId wanted, int players, int pullsPerPlayer, long seed) {
        if (players < 1 || pullsPerPlayer < 1 || (long) players * pullsPerPlayer > MAX_SIMULATED_PULLS) {
            throw new IllegalArgumentException("Simulate between 1 and " + MAX_SIMULATED_PULLS + " pulls in total");
        }
        int top = table.table().tiers().getFirst().rarity();
        boolean targeted = table.table().tiers().getFirst().distribution() instanceof Distribution.Targeted;
        MonteCarloReport report = MonteCarlo.run(setup, setting.funding(), targeted ? wanted : null, players, pullsPerPlayer, seed,
                result -> wanted == null ? result.rarity() == top && result.featured() : result.item().equals(wanted));
        OptionalInt spark = spark();
        // a player the simulation gave up on got there with the spark if it is within reach
        OptionalDouble withSpark = spark.isPresent() && spark.getAsInt() <= pullsPerPlayer
                ? Arrays.stream(report.pullsToGoal()).map(pulls -> pulls == 0 ? spark.getAsInt() : Math.min(pulls, spark.getAsInt())).average()
                : OptionalDouble.empty();
        return new Simulation(report, report.meanPullsToGoal(), withSpark, spark);
    }

    /** A tier's rate on each pull since its last hit, up to the pull that is certain. Empty without pity. */
    public static List<Ppm> pityCurve(RateTable table, int rarity) {
        for (Tier tier : table.tiers()) {
            PityRule pity = tier.pity();
            if (tier.rarity() == rarity && pity != null && tier.base() instanceof TierBase.Fixed(Ppm base)) {
                List<Ppm> rates = new ArrayList<>();
                for (int pull = 1; pull <= 1_000; pull++) {
                    Ppm rate = pity.hard() != null && pull >= pity.hard() ? new Ppm(Ppm.SCALE) : pity.curve().rate(base, pull);
                    rates.add(rate);
                    if (rate.value() == Ppm.SCALE) {
                        break;
                    }
                }
                return rates;
            }
        }
        return List.of();
    }
}
