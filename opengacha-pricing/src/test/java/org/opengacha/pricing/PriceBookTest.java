package org.opengacha.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Money;
import org.opengacha.config.BannerTypeDef;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.JurisdictionPoliciesDef.EstimateMethod;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.StoreProductsDef.Store;
import tools.jackson.databind.json.JsonMapper;

/** Unit prices, conversion through shops, costs of odds, and leftovers. */
class PriceBookTest {

    private static final Instant NOW = Instant.parse("2027-01-15T00:00:00Z");
    private static final CurrencyId GEM = new CurrencyId("gem");

    /** A ticket costs 160 gems in bulk and 180 on its own; a voucher three tickets; stars are only earned. */
    static final LoadedConfig CONFIG = ConfigLoader.load(new ConfigSource("prices.yaml", """
            currencies: { gem: { kind: premium }, ticket: { kind: token }, voucher: { kind: token }, star: { kind: standard }, late: { kind: token } }
            store_products:
              version: 1
              products:
                small: { store_ids: { apple: s, google: s }, grants: { gem_paid: 60 } }
                big:   { store_ids: { apple: b, google: b }, grants: { gem_paid: 300, gem_free: 30 } }
                first: { store_ids: { apple: f }, grants: { gem_paid: 10 } }
            price_catalog:
              version: 7
              default_currency: EUR
              packs:
                small: { prices: { apple: { EUR: 99, JPY: 160 }, google: { EUR: 119 } } }
                big:   { prices: { apple: { EUR: 499, JPY: 800 }, google: { EUR: 499 } } }
                first: { promotional: true, prices: { apple: { EUR: 9999 } } }
            shop:
              id: shop
              version: 1
              offers:
                - { id: ten,     grant: { currency: ticket, amount: 10 }, price: { currency: gem, amount: 1600 } }
                - { id: one,     grant: { currency: ticket, amount: 1 },  price: { currency: gem, amount: 180 } }
                - { id: starred, grant: { currency: ticket, amount: 1 },  price: { currency: star, amount: 5 } }
                - { id: voucher, grant: { currency: voucher, amount: 1 }, price: { currency: ticket, amount: 3 } }
                - { id: late,    grant: { currency: late, amount: 1 },    price: { currency: gem, amount: 1 }, available: { from: "2028-01-01T00:00:00Z" } }
            """));

    private static PriceBook book(EstimateMethod method, @Nullable Store platform, String money) {
        return new PriceBook(CONFIG.priceCatalog(), CONFIG.shops().values(), method, platform, money, NOW);
    }

    private static @Nullable Money worth(PriceBook book, String currency, long amount) {
        return book.estimate(new CurrencyId(currency), amount).map(MoneyEstimate::money).orElse(null);
    }

    @Test
    void paidCurrencyFollowsThePacks() {
        PriceBook highest = book(EstimateMethod.NO_DISCOUNT, Store.APPLE, "EUR");
        assertThat(worth(highest, "gem", 160)).as("160 × 499 / 300 = 266.13").isEqualTo(Money.of(266, "EUR"));
        assertThat(worth(highest, "gem", 1600)).as("rounded once, not per pull").isEqualTo(Money.of(2661, "EUR"));
        assertThat(highest.estimate(GEM, 1).orElseThrow().priceCatalogVersion()).isEqualTo(7);
        assertThat(worth(book(EstimateMethod.SMALLEST_PACK, Store.APPLE, "EUR"), "gem", 160)).isEqualTo(Money.of(264, "EUR"));
        assertThat(worth(book(EstimateMethod.NO_DISCOUNT, Store.GOOGLE, "EUR"), "gem", 60)).isEqualTo(Money.of(119, "EUR"));
        assertThat(worth(book(EstimateMethod.NO_DISCOUNT, null, "EUR"), "gem", 60)).as("the dearest store").isEqualTo(Money.of(119, "EUR"));
        assertThat(worth(book(EstimateMethod.NO_DISCOUNT, Store.APPLE, "JPY"), "gem", 160)).isEqualTo(Money.of(427, "JPY"));
        assertThat(worth(book(EstimateMethod.NO_DISCOUNT, Store.WEB, "EUR"), "gem", 160)).as("nothing sold there").isNull();
    }

    @Test
    void otherCurrenciesFollowTheShops() {
        PriceBook book = book(EstimateMethod.NO_DISCOUNT, Store.APPLE, "EUR");
        assertThat(worth(book, "ticket", 1)).as("180 gems: the bulk price is a discount").isEqualTo(Money.of(299, "EUR"));
        assertThat(worth(book, "voucher", 1)).as("540 gems, exactly").isEqualTo(Money.of(898, "EUR"));
        assertThat(worth(book, "star", 100)).as("only earned").isNull();
        assertThat(worth(book, "late", 1)).as("not sold yet").isNull();
    }

    @Test
    void oddsInMoney() {
        var odds = JsonMapper.builder().build().readTree("""
                {"tiers": [{"rarity": 5, "consolidated_ppm": 16000}], "featured": {"expected_pulls": 93.75, "worst_case": 180}}
                """);
        var cost = List.of(new BannerTypeDef.PullCost(new CurrencyId("star"), 1), new BannerTypeDef.PullCost(GEM, 160));
        BannerCosts costs = BannerCosts.of(odds, cost, book(EstimateMethod.NO_DISCOUNT, Store.APPLE, "EUR"));
        assertThat(costs.currency()).isEqualTo(GEM);
        assertThat(costs.worstCaseFeatured().money()).isEqualTo(Money.of(47_904, "EUR"));
        assertThat(costs.expectedFeatured().money()).isEqualTo(Money.of(24_950, "EUR"));
        assertThat(costs.byRarity().getFirst().expected().money()).as("62.5 pulls").isEqualTo(Money.of(16_633, "EUR"));
        assertThat(BannerCosts.of(odds, cost.subList(0, 1), book(EstimateMethod.NO_DISCOUNT, Store.APPLE, "EUR"))).isNull();
        assertThat(Fraction.of(new BigDecimal("1E+2")).rounded()).isEqualTo(100);
    }

    @Test
    void leftovers() {
        assertThat(Leftovers.least(List.of(60L, 330L, 1090L, 2240L), 1600)).as("1090 + 330 + 3 × 60").hasValue(0);
        assertThat(Leftovers.least(List.of(330L, 1090L, 2240L), 1600)).as("5 × 330").hasValue(50);
        assertThat(Leftovers.least(List.of(60L), 160)).hasValue(20);
        assertThat(Leftovers.least(List.of(), 160)).isEqualTo(OptionalLong.empty());
        assertThat(Leftovers.least(List.of(7L, 60L), 1_000_000_000L)).as("too large to search").isEmpty();
        Random random = new Random(5);
        for (int i = 0; i < 200; i++) {
            List<Long> packs = new ArrayList<>();
            for (int p = 0; p <= random.nextInt(3); p++) {
                packs.add(1L + random.nextInt(40));
            }
            long price = 1 + random.nextInt(150);
            assertThat(Leftovers.least(packs, price)).as(packs + " for " + price).hasValue(slow(packs, price));
        }
    }

    private static long slow(List<Long> packs, long open) {
        if (open <= 0) {
            return -open;
        }
        long[] best = new long[(int) open + 1];
        for (int left = 1; left <= open; left++) {
            best[left] = Long.MAX_VALUE;
            for (long pack : packs) {
                best[left] = Math.min(best[left], pack >= left ? pack - left : best[(int) (left - pack)]);
            }
        }
        return best[(int) open];
    }
}
