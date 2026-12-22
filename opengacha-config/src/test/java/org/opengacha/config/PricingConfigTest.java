package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Price catalogs and jurisdiction policies (design §13). */
class PricingConfigTest {

    @Test
    void theExamplesLoadAndSurviveStorage() {
        LoadedConfig config = Examples.load();
        PriceCatalogDef prices = config.priceCatalog();
        assertThat(prices.packs()).extracting(PriceCatalogDef.Pack::product).containsExactly("gems_330", "gems_60", "starter_pack");
        assertThat(prices.packs().getFirst()).satisfies(pack -> {
            assertThat(pack.paid()).isEqualTo(300);
            assertThat(pack.bonus()).isEqualTo(30);
        });
        assertThat(PriceCatalogDef.parse(1, prices.canonical()).canonical()).isEqualTo(prices.canonical());
        assertThat(PriceCatalogDef.parse(1, prices.canonical()).packs()).isEqualTo(prices.packs());

        JurisdictionPoliciesDef policies = config.jurisdictionPolicies();
        assertThat(JurisdictionPoliciesDef.parse(1, policies.canonical()).policies()).isEqualTo(policies.policies());
        assertThat(policies.forCountry("FR").moneyEstimate()).isEqualTo(JurisdictionPoliciesDef.MoneyDisplay.REQUIRED);
        assertThat(policies.forCountry("US").id()).isEqualTo("DEFAULT");
        assertThat(policies.forCountry(null).id()).isEqualTo("DEFAULT");
        assertThat(JurisdictionPoliciesDef.EU_COUNTRIES).hasSize(27).isSubsetOf(java.util.Locale.getISOCountries());
    }

    private static List<String> problems(String yaml) {
        return assertThatExceptionOfType(InvalidConfigException.class).isThrownBy(() -> ConfigLoader.load(new ConfigSource("t.yaml", yaml)))
                .actual().problems().stream().map(Problem::toString).toList();
    }

    private static List<String> prices(String packs) {
        return problems("""
                currencies: { gem: { kind: premium } }
                store_products: { version: 1, products: { a: { store_ids: { web: a }, grants: { gem_paid: 5 } } } }
                price_catalog: { version: 1, default_currency: EUR, packs: { %s } }
                """.formatted(packs));
    }

    @Test
    void wrongPrices() {
        assertThat(prices("b: { prices: { web: { EUR: 1 } } }")).singleElement().asString().contains("unknown store product b");
        assertThat(prices("a: { prices: { apple: { EUR: 1 } } }")).singleElement().asString().contains("not sold there");
        assertThat(prices("a: { prices: { web: { EURO: 1 } } }")).anySatisfy(p -> assertThat(p).contains("ISO 4217"));
        assertThat(prices("a: { prices: { web: { USD: 1 } } }")).singleElement().asString().contains("gem on web in EUR");
        assertThat(prices("a: { promotional: true, prices: { web: { EUR: 1 } } }")).singleElement().asString().contains("not promotional");
    }

    @Test
    void wrongPolicies() {
        String start = "jurisdiction_policies: { version: 1, policies: { ";
        assertThat(problems(start + "XX: {} } }")).singleElement().asString().contains("ISO 3166-1");
        assertThat(problems(start + "GROUP: {} } }")).singleElement().asString().contains("missing required key 'countries'");
        assertThat(problems(start + "DE: { countries: [FR] } } }")).singleElement().asString().contains("a name of its own");
        assertThat(problems(start + "DE: {}, GROUP: { countries: [DE] } } }")).singleElement().asString().contains("already covered by policy DE");
        assertThat(problems(start + "DE: { minors: { paid_currency: never } } } }")).singleElement().asString().contains("must be one of");
    }

    @Test
    void currenciesCannotBeSoldInACircle() {
        assertThat(problems("""
                currencies: { a: { kind: token }, b: { kind: token }, c: { kind: token } }
                shop:
                  id: s
                  version: 1
                  offers:
                    - { id: x, grant: { currency: a, amount: 1 }, price: { currency: b, amount: 1 } }
                    - { id: y, grant: { currency: b, amount: 1 }, price: { currency: c, amount: 1 } }
                    - { id: z, grant: { currency: c, amount: 1 }, price: { currency: a, amount: 1 } }
                """)).singleElement().asString().contains("can be exchanged for itself");
    }
}
