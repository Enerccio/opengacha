package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;

/** Currencies (design §8.1) and the bundle-wide checks of §7.6 rule 7. */
class CurrencyConfigTest {

    private final LoadedConfig config = Examples.load();

    @Test
    void currenciesLoad() {
        CurrencyDef spark = config.currencies().get(new CurrencyId("spark_limited"));

        assertThat(spark.kind()).isEqualTo(CurrencyDef.Kind.TOKEN);
        assertThat(spark.scope()).isEqualTo(new CurrencyDef.Scope(CurrencyDef.ScopeType.POOL, "limited_char"));
        assertThat(spark.cap()).isEqualTo(300);
        assertThat(spark.onOverflow()).isEqualTo(
                new CurrencyDef.Policy(CurrencyDef.Action.CONVERT, new CurrencyId("exchange_star"), 1, 10));
        assertThat(spark.spendOrder()).isEqualTo(CurrencyDef.DEFAULT_SPEND_ORDER);
        assertThat(config.currencies().get(new CurrencyId("premium")).fundingSources())
                .containsExactly("premium_paid", "premium_free");
    }

    @Test
    void theExampleBundlePassesTheBundleChecks() {
        assertThat(BundleChecks.check(config)).isEmpty();
    }

    private static List<String> problems(String yaml) {
        List<ConfigSource> sources = new ArrayList<>(Examples.sources());
        sources.add(new ConfigSource("test.yaml", yaml));
        return assertThatExceptionOfType(InvalidConfigException.class)
                .isThrownBy(() -> ConfigLoader.load(sources))
                .actual().problems().stream().map(Problem::toString).toList();
    }

    @Test
    void currencyRules() {
        assertThat(problems("""
                currencies:
                  gems: { kind: premium, cap: 10, on_overflow: { action: discard } }
                  points: { kind: token, scope: { type: banner, banner: weapon_2027_01 } }
                  coins: { kind: standard, cap: 5 }
                  loop_a: { kind: token, cap: 1, on_overflow: { action: convert, to: loop_b, ratio: "1:1" } }
                  loop_b: { kind: token, cap: 1, on_overflow: { action: convert, to: loop_a, ratio: "2:x" } }
                  order: { kind: premium, spend_order: [paid, free] }
                """)).containsExactly(
                "test.yaml:2:9: currencies.gems: a premium currency is bought with money: it can have no scope and no cap",
                "test.yaml:3:11: currencies.points: a scoped currency needs on_scope_end (convert, expire or keep); there is no default",
                "test.yaml:4:10: currencies.coins: a cap needs on_overflow (convert or discard)",
                "test.yaml:6:85: currencies.loop_b.on_overflow.ratio: expected a ratio of two positive whole numbers such as \"1:10\", got '2:x'",
                "test.yaml:7:40: currencies.order.spend_order: must list free_expiring, free and paid, each once",
                "test.yaml:5:3: currencies.loop_a: converts to unknown currency loop_b");
        assertThat(problems("""
                currencies:
                  loop_a: { kind: token, cap: 1, on_overflow: { action: convert, to: loop_b, ratio: "1:1" } }
                  loop_b: { kind: token, cap: 1, on_overflow: { action: convert, to: loop_a, ratio: "1:1" } }
                  lost: { kind: token, scope: { type: tag, tag: nothing_has_this }, on_scope_end: { action: convert, to: nowhere, ratio: "1:1" } }
                """)).containsExactly(
                "test.yaml:4:3: currencies.lost: converts to unknown currency nowhere",
                "test.yaml:4:3: currencies.lost: scope: no pity pool has the tag nothing_has_this",
                "test.yaml:2:3: currencies.loop_a: overflow conversions loop: loop_a -> loop_b -> loop_a",
                "test.yaml:3:3: currencies.loop_b: overflow conversions loop: loop_b -> loop_a -> loop_b");
    }

    @Test
    void grantedCurrenciesMustExistAndFitTheBanner() {
        List<ConfigSource> sources = new ArrayList<>();
        for (ConfigSource source : Examples.sources()) {
            String text = source.text();
            if (source.name().equals("currencies.yaml")) {
                text = text.replace("  exchange_dust:  { kind: standard }\n", "")
                        .replace("scope: { type: pool, pool: limited_char }", "scope: { type: pool, pool: standard }");
            }
            if (source.name().equals("rewards.yaml")) {
                text = text.replace("any_of: [premium_paid, premium_free, ticket_limited]", "any_of: [premium_paid, gold]");
            }
            sources.add(new ConfigSource(source.name(), text));
        }

        List<String> problems = BundleChecks.check(ConfigLoader.load(sources)).stream().map(Problem::toString).toList();

        assertThat(problems).containsExactly(
                "limited_char.yaml:9:3: rate_table(limited_char v1).reward_rules: grants unknown currency exchange_dust",
                "limited_char.yaml:9:3: rate_table(limited_char v1).reward_rules: funded_by tests 'gold', which no currency reports"
                        + " (known: cosmetic_token, exchange_star, premium_free, premium_paid, spark_limited, ticket_limited)",
                "banners.yaml:25:3: banner(limited_aria_2027_01): rate table limited_char v1 grants spark_limited,"
                        + " which is scoped to pity pool standard, but the banner uses limited_char",
                "acquisition.yaml:19:3: acquisition_rules.acq_weapon: grants unknown currency exchange_dust",
                "shop.yaml:17:7: shop(exchange_shop).offers(dust_ticket): costs unknown currency exchange_dust");
    }

    @Test
    void bannerTypesSayWhatAPullCosts() {
        BannerTypeDef limited = config.bannerTypes().get(new org.opengacha.common.id.BannerTypeId("limited_character"));
        assertThat(limited.cost()).containsExactly(
                new BannerTypeDef.PullCost(new CurrencyId("ticket_limited"), 1),
                new BannerTypeDef.PullCost(new CurrencyId("premium"), 160));
        assertThat(limited.pullCounts()).containsExactly(1, 10);

        assertThat(problems("""
                banner_types:
                  odd:
                    pity_pool: standard
                    cost: [{ currency: premium, amount: 0 }, { currency: gold, amount: 5 }, { currency: gold, amount: 6 }]
                    pull_counts: [10, 10, 500]
                """)).containsExactly(
                "test.yaml:4:41: banner_types.odd.cost.amount: must be between 1 and 1000000000, got 0",
                "test.yaml:4:77: banner_types.odd.cost: lists gold twice",
                "test.yaml:5:23: banner_types.odd.pull_counts: lists 10 twice",
                "test.yaml:5:27: banner_types.odd.pull_counts: must be between 1 and 100, got 500");
    }
}
