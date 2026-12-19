package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;

/** Exchange shops (design §8.5). */
class ShopConfigTest {

    private static final BannerId ARIA = new BannerId("limited_aria_2027_01");

    private final LoadedConfig config = Examples.load();

    @Test
    void theExampleShopLoads() {
        ShopDef shop = config.shops().get("exchange_shop");

        assertThat(shop.version()).isEqualTo(1);
        assertThat(shop.offers()).extracting(ShopDef.Offer::id).containsExactly("spark_featured", "star_standard_5", "dust_ticket");
        ShopDef.Offer spark = shop.offer("spark_featured");
        assertThat(spark.goods()).isEqualTo(new ShopDef.Goods.Featured(ARIA, 5));
        assertThat(spark.price()).isEqualTo(new ShopDef.Price(new CurrencyId("spark_limited"), 200));
        assertThat(spark.limit()).isEqualTo(new ShopDef.Limit(1, ShopDef.Reset.NEVER));
        assertThat(spark.available()).isEqualTo(new ShopDef.Availability(null, null, ARIA));
        ShopDef.Offer star = shop.offer("star_standard_5");
        assertThat(star.goods()).isEqualTo(new ShopDef.Goods.Item(new ItemId("char_a"), 1));
        assertThat(star.limit()).isEqualTo(new ShopDef.Limit(1, ShopDef.Reset.MONTHLY));
        assertThat(star.available().from()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));
        assertThat(shop.offer("dust_ticket").goods()).isEqualTo(new ShopDef.Goods.Currency(new CurrencyId("ticket_limited"), 1));
        assertThat(shop.contentHash()).hasSize(64).isEqualTo(Examples.load().shops().get("exchange_shop").contentHash());
        assertThat(BundleChecks.check(config)).isEmpty();

        // the featured items come from the bound rate table
        assertThat(ShopDef.featured(config.rateTable("limited_char", 1).table(), 5)).containsExactly(new ItemId("char_aria"));
        assertThat(ShopDef.featured(config.rateTable("limited_char", 1).table(), null)).containsExactly(new ItemId("char_aria"));
        assertThat(ShopDef.featured(config.rateTable("limited_char", 1).table(), 3)).isEmpty();
    }

    private static List<String> loadProblems(String yaml) {
        List<ConfigSource> sources = new ArrayList<>(Examples.sources());
        sources.add(new ConfigSource("test.yaml", yaml));
        return assertThatExceptionOfType(InvalidConfigException.class)
                .isThrownBy(() -> ConfigLoader.load(sources))
                .actual().problems().stream().map(Problem::toString).toList();
    }

    @Test
    void offersAreChecked() {
        assertThat(loadProblems("""
                shop:
                  id: broken
                  version: 1
                  offers:
                    - { id: a, item: char_a, grant: { currency: premium, amount: 1 }, price: { currency: premium, amount: 1 } }
                    - { id: b, item: char_a, price: { currency: premium, amount: 1 }, limit: { per_player: 1, reset: hourly } }
                    - { id: c, items_from: { banner: limited_aria_2027_01 }, count: 2, price: { currency: premium, amount: 1 } }
                    - { id: d, item: char_a, price: { currency: premium, amount: 1 },
                        available: { from: "2027-02-01T00:00:00Z", to: "2027-01-01T00:00:00Z" } }
                    - { id: e, item: char_a, price: { currency: premium, amount: 1 } }
                    - { id: e, item: char_b, price: { currency: premium, amount: 1 } }
                """)).containsExactly(
                "test.yaml:5:7: shop(broken).offers[0]: an offer gives exactly one of 'item', 'items_from' or 'grant'; got item, grant",
                "test.yaml:6:102: shop(broken).offers[1].limit.reset: must be one of never, daily, weekly, monthly, got 'hourly'",
                "test.yaml:7:62: shop(broken).offers[2].count: count only goes with 'item'",
                "test.yaml:9:20: shop(broken).offers[3].available: 'from' must be before 'to'",
                "test.yaml:11:7: shop(broken).offers[5]: offer e is listed twice");
    }

    @Test
    void namesAreCheckedAgainstTheBundle() {
        List<ConfigSource> sources = new ArrayList<>(Examples.sources());
        sources.add(new ConfigSource("test.yaml", """
                shop:
                  id: unknowns
                  version: 1
                  offers:
                    - { id: a, item: nope, price: { currency: nothing, amount: 1 } }
                    - { id: b, items_from: { banner: limited_aria_2027_01, rarity: 3 }, price: { currency: premium, amount: 1 },
                        available: { while_banner_live: gone } }
                    - { id: c, grant: { currency: premium, amount: 1 }, price: { currency: premium, amount: 1 } }
                """));
        assertThat(BundleChecks.check(ConfigLoader.load(sources)).stream().map(Problem::toString).toList()).containsExactly(
                "test.yaml:5:7: shop(unknowns).offers(a): costs unknown currency nothing",
                "test.yaml:5:7: shop(unknowns).offers(a): sells unknown item nope",
                "test.yaml:6:7: shop(unknowns).offers(b): banner limited_aria_2027_01's rate table limited_char v1 has no featured items at rarity 3",
                "test.yaml:6:7: shop(unknowns).offers(b): is available while unknown banner gone is live",
                "test.yaml:8:7: shop(unknowns).offers(c): sells premium for itself");
    }
}
