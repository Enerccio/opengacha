package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.Tag;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.ReferenceTables;

/** Plan 4.1: the example files describe exactly the reference tables the engine tests build in code. */
class ConfigLoaderTest {

    private final LoadedConfig config = Examples.load();

    @Test
    void rateTablesMatchTheReferenceTables() {
        assertThat(config.rateTable("limited_char", 1).table()).isEqualTo(ReferenceTables.limitedCharacter());
        assertThat(config.rateTable("limited_weapon", 1).table()).isEqualTo(ReferenceTables.limitedWeapon());
        assertThat(config.rateTable("limited_spark", 1).table()).isEqualTo(ReferenceTables.spark());
        assertThat(config.rateTable("standard", 1).table()).isEqualTo(ReferenceTables.standardSplit());
        assertThat(config.rateTable("limited_duo", 1).table()).isEqualTo(ReferenceTables.multiFeatured());
        assertThat(config.rateTable("cosmetic_roll", 1).table()).isEqualTo(ReferenceRules.cosmeticRoll());
    }

    @Test
    void rewardRulesMatchTheReferenceRulesAndArePinned() {
        assertThat(config.rewardRules("std_pull_rewards", 3)).isEqualTo(ReferenceRules.standardPullRewards());
        assertThat(config.rewardRules("cosmetic_rewards", 1)).isEqualTo(ReferenceRules.cosmeticRules());
        assertThat(config.rateTable("limited_char", 1).rules()).isEqualTo(ReferenceRules.standardPullRewards());
        assertThat(config.rateTable("cosmetic_roll", 1).rules()).isEqualTo(ReferenceRules.cosmeticRules());
        assertThat(config.rateTable("limited_weapon", 1).rules()).isNull();
    }

    @Test
    void catalogDefinitions() {
        assertThat(config.items()).hasSize(36);
        assertThat(config.categories()).hasSize(4);
        assertThat(config.categories().get(ReferenceTables.CHARACTER).acquisition()).isEqualTo("acq_character");
        assertThat(config.pityPools().get(new PityPoolId("limited_char")).tags())
                .containsExactlyInAnyOrder(new Tag("limited"), new Tag("character"));
        assertThat(config.itemCatalog().tags(new ItemId("char_aria"))).isEqualTo(Set.of(new Tag("limited"), new Tag("fire")));
        assertThat(config.rateTable("limited_char", 1).hash()).matches("[0-9a-f]{64}");
        assertThat(config.rateTable("limited_char", 1).location().file()).isEqualTo("limited_char.yaml");
    }
}
