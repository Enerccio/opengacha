package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Plan 4.2: every problem names the file, line and path; all problems are reported at once. */
class ConfigProblemsTest {

    private static final String POOL_HEADER = """
            pity_pools:
              p: { counters: [c5, lost] }
            """;

    private static String table(String tiers, String distribution) {
        return POOL_HEADER + """
                rate_table:
                  id: t
                  version: 1
                  pity_pool: p
                  tiers:
                %s
                  distribution:
                %s
                """.formatted(tiers.indent(4).stripTrailing(), distribution.indent(4).stripTrailing());
    }

    private static final String SIMPLE_TIERS = """
            - { rarity: 5, base: 6_000, pity: { counter: c5, hard: 90 }, resets: [c5] }
            - { rarity: 3, base: remainder }
            """;

    private static final String SIMPLE_DISTRIBUTION = """
            5: { strategy: uniform, pool: { ref: pool_standard_5 } }
            3: { strategy: uniform, pool: { ref: pool_weapons_3 } }
            """;

    private static List<String> problems(String yaml) {
        return assertThatExceptionOfType(InvalidConfigException.class)
                .isThrownBy(() -> ConfigLoader.load(Examples.catalog(), new ConfigSource("test.yaml", yaml)))
                .actual()
                .problems()
                .stream()
                .map(Problem::toString)
                .toList();
    }

    @Test
    void aValidMinimalTableLoads() {
        LoadedConfig config = ConfigLoader.load(Examples.catalog(), new ConfigSource("test.yaml", table(SIMPLE_TIERS, SIMPLE_DISTRIBUTION)));

        assertThat(config.rateTable("t", 1).table().tiers()).hasSize(2);
    }

    @Test
    void unknownKeysAreErrors() {
        assertThat(problems(table(SIMPLE_TIERS.replace("hard: 90", "hard: 90, hrad: 80"), SIMPLE_DISTRIBUTION)))
                .containsExactly("test.yaml:8:64: rate_table(t v1).tiers[0].pity: unknown key 'hrad'");
    }

    @Test
    void missingKeysAndWrongTypes() {
        assertThat(problems(table(SIMPLE_TIERS.replace("base: 6_000, ", ""), SIMPLE_DISTRIBUTION)))
                .containsExactly("test.yaml:8:7: rate_table(t v1).tiers[0]: missing required key 'base'");
        assertThat(problems(table(SIMPLE_TIERS.replace("6_000", "lots"), SIMPLE_DISTRIBUTION)))
                .containsExactly("test.yaml:8:26: rate_table(t v1).tiers[0].base: expected a whole number, got 'lots'");
        assertThat(problems(table(SIMPLE_TIERS.replace("6_000", "2_000_000"), SIMPLE_DISTRIBUTION)))
                .containsExactly("test.yaml:8:26: rate_table(t v1).tiers[0].base: must be between 0 and 1000000, got 2000000");
    }

    @Test
    void unknownReferences() {
        assertThat(problems(table(SIMPLE_TIERS, SIMPLE_DISTRIBUTION.replace("pool_standard_5", "pool_nope"))))
                .containsExactly("test.yaml:11:35: rate_table(t v1).distribution.5.pool: unknown pool pool_nope");
        assertThat(problems(table(SIMPLE_TIERS.replace("counter: c5", "counter: c6"), SIMPLE_DISTRIBUTION)))
                .containsExactly("test.yaml:8:7: rate_table(t v1): tier 5: uses counter 'c6', which the pity pool does not declare");
        assertThat(problems(table(SIMPLE_TIERS, SIMPLE_DISTRIBUTION) + "  reward_rules: { id: nope, version: 1 }\n"))
                .containsExactly("test.yaml:13:17: rate_table(t v1).reward_rules: unknown reward_rules nope v1");
    }

    @Test
    void itemRaritiesMustMatchTheirTier() {
        assertThat(problems(table(SIMPLE_TIERS, SIMPLE_DISTRIBUTION.replace("pool_standard_5", "pool_standard_4"))))
                .containsExactly("test.yaml:8:7: rate_table(t v1).distribution.5: items char_x, char_y, char_m, char_n, wpn_4a, wpn_4b are rarity 4, but are in tier 5");
    }

    @Test
    void engineProblemsPointAtTheirTier() {
        String tiers = """
                - { rarity: 5, base: 600_000 }
                - { rarity: 4, base: 600_000 }
                - { rarity: 3, base: remainder }
                """;
        String distribution = SIMPLE_DISTRIBUTION + "4: { strategy: uniform, pool: { ref: pool_standard_4 } }\n";

        assertThat(problems(table(tiers, distribution)))
                .containsExactly("test.yaml:4:3: rate_table(t v1): the fixed base rates add up to 1200000 ppm, more than 1,000,000");
    }

    @Test
    void splitBranchesCheckTheirCategories() {
        String distribution = """
                5:
                  strategy: split
                  branches:
                    - { id: character, share: 500_000, categories: [character], then: { strategy: uniform, pool: { ref: pool_standard_weapon_5 } } }
                    - { id: weapon, share: 500_000, then: { strategy: uniform, pool: { ref: pool_standard_weapon_5 } } }
                3: { strategy: uniform, pool: { ref: pool_weapons_3 } }
                """;

        assertThat(problems(table(SIMPLE_TIERS, distribution)))
                .containsExactly("test.yaml:14:75: rate_table(t v1).distribution.5.branches[0].then: items wpn_s1, wpn_s2, wpn_s3, wpn_s4, wpn_s5 are in category weapon, but branch 'character' is for [character]");
    }

    @Test
    void referenceCyclesAreFound() {
        String yaml = """
                reward_rules:
                  id: loop
                  version: 1
                  groups:
                    - id: again
                      match: all
                      rules:
                        - roll: { table: { id: t, version: 1 } }
                ---
                """ + table(SIMPLE_TIERS, SIMPLE_DISTRIBUTION) + "  reward_rules: { id: loop, version: 1 }\n";

        assertThat(problems(yaml)).anyMatch(problem -> problem.contains(
                "reference cycle: reward_rules loop v1 -> rate_table t v1 -> reward_rules loop v1"));
    }

    @Test
    void rollsDeeperThanAllowedAreRejected() {
        String yaml = """
                reward_rules:
                  id: outer
                  version: 1
                  groups:
                    - id: roll
                      match: all
                      rules:
                        - roll: { table: { id: cosmetic, version: 1 } }
                ---
                reward_rules:
                  id: inner
                  version: 1
                  groups:
                    - { id: roll, match: all, rules: [ { roll: { table: { id: nothing_table, version: 1 } } } ] }
                ---
                pity_pools: { none: { counters: [] } }
                rate_table:
                  id: cosmetic
                  version: 1
                  pity_pool: none
                  tiers: [ { rarity: 1, base: 20_000 }, { rarity: 0, base: remainder } ]
                  distribution:
                    1: { strategy: uniform, pool: { ref: pool_cosmetics } }
                    0: { strategy: uniform, pool: { ref: pool_nothing } }
                  reward_rules: { id: inner, version: 1 }
                ---
                rate_table:
                  id: nothing_table
                  version: 1
                  pity_pool: none
                  tiers: [ { rarity: 0, base: remainder } ]
                  distribution:
                    0: { strategy: uniform, pool: { ref: pool_nothing } }
                """;

        assertThat(problems(yaml)).containsExactly(
                "test.yaml:2:3: reward_rules(outer v1): Rule set outer rolls 2 level(s) deep, more than its max roll depth of 1");
    }

    @Test
    void ruleProblems() {
        String yaml = """
                reward_rules:
                  id: r
                  version: 1
                  groups:
                    - id: g
                      match: sometimes
                      rules:
                        - when: { rarity: 5, colour: red }
                          grant: { currency: gold }
                        - when: { featured: true }
                """;

        assertThat(problems(yaml)).containsExactly(
                "test.yaml:6:14: reward_rules(r v1).groups[0].match: must be one of all, first, got 'sometimes'");
    }

    @Test
    void ruleProblemsInsideAValidGroup() {
        String yaml = """
                reward_rules:
                  id: r
                  version: 1
                  groups:
                    - id: g
                      match: all
                      rules:
                        - when: { rarity: 5, colour: red }
                          grant: { currency: gold }
                        - when: { featured: true }
                """;

        assertThat(problems(yaml)).containsExactly(
                "test.yaml:8:30: reward_rules(r v1).groups[0].rules[0].when: unknown condition 'colour'",
                "test.yaml:9:18: reward_rules(r v1).groups[0].rules[0].grant: missing required key 'amount'");
    }

    @Test
    void yamlLevelProblems() {
        assertThat(problems("items: { a: 1\n")).singleElement().asString().startsWith("test.yaml:2:1: YAML syntax error");
        assertThat(problems("items:\n  char_q: { category: character, rarity: 5, rarity: 4 }\n"))
                .containsExactly("test.yaml:2:45: key 'rarity' appears more than once (first at line 2)");
        assertThat(problems("item: {}\n")).containsExactly("test.yaml:1:1: unknown key 'item'");
        assertThat(problems("items:\n  char_a: { category: character, rarity: 5 }\n"))
                .containsExactly("test.yaml:2:3: items.char_a: item char_a is already defined at catalog.yaml:13:3");
    }

    @Test
    void reportsEveryProblemAtOnce() {
        String broken = table(SIMPLE_TIERS.replace("hard: 90", "hard: zero"), SIMPLE_DISTRIBUTION.replace("pool_weapons_3", "pool_nope"));

        assertThat(problems(broken)).hasSize(2);
    }
}
