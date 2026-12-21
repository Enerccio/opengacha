package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;

/** Store products (design §12). */
class StoreProductsConfigTest {

    private static final CurrencyId PREMIUM = new CurrencyId("premium");

    @Test
    void theExampleLoads() {
        StoreProductsDef products = Examples.load().storeProducts();

        assertThat(products.version()).isEqualTo(1);
        assertThat(products.products()).extracting(StoreProductsDef.Product::id).containsExactly("gems_60", "gems_330", "starter_pack");
        StoreProductsDef.Product bonus = products.products().get(1);
        assertThat(bonus.storeIds()).isEqualTo(Map.of(StoreProductsDef.Store.APPLE, "com.example.game.gems330",
                StoreProductsDef.Store.GOOGLE, "gems_330", StoreProductsDef.Store.WEB, "gems_330"));
        assertThat(bonus.grants()).containsExactlyInAnyOrder(new StoreProductsDef.Grant(PREMIUM, true, 300),
                new StoreProductsDef.Grant(PREMIUM, false, 30));
        assertThat(products.contentHash()).hasSize(64).isEqualTo(Examples.load().storeProducts().contentHash());
    }

    private static List<String> problems(String products) {
        return assertThatExceptionOfType(InvalidConfigException.class).isThrownBy(() -> ConfigLoader.load(new ConfigSource("t.yaml", """
                currencies:
                  gem:  { kind: premium }
                  coin: { kind: standard }
                store_products:
                  version: 1
                  products:
                """ + products.indent(4)))).actual().problems().stream().map(Problem::toString).toList();
    }

    @Test
    void mistakesAreReported() {
        assertThat(problems("a: { store_ids: { web: a }, grants: { coin: 5 } }")).singleElement().asString().contains("exactly one paid currency");
        assertThat(problems("a: { store_ids: { web: a }, grants: { gem: 5 } }")).singleElement().asString().contains("unknown currency");
        assertThat(problems("a: { store_ids: { }, grants: { gem_paid: 5 } }")).singleElement().asString().contains("at least one store");
        assertThat(problems("a: { store_ids: { steam: a }, grants: { gem_paid: 5 } }")).anySatisfy(p -> assertThat(p).contains("unknown key 'steam'"));
        assertThat(problems("a: { store_ids: { web: x }, grants: { gem_paid: 5 } }\nb: { store_ids: { web: x }, grants: { gem_paid: 6 } }"))
                .singleElement().asString().contains("already used by product a");
    }
}
