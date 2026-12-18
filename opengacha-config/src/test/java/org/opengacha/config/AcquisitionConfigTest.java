package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.AcquisitionRulesDef.CurrencyGrant;
import org.opengacha.config.AcquisitionRulesDef.Rule;

/** Acquisition rules (design §8.4) and grant sources (§11.4). */
class AcquisitionConfigTest {

    private static final CurrencyId STAR = new CurrencyId("exchange_star");

    private final LoadedConfig config = Examples.load();

    @Test
    void rulesResolvePerRarityWithMergedOverrides() {
        AcquisitionRulesDef rules = config.acquisitionRules().get("acq_character");

        assertThat(rules.version()).isEqualTo(2);
        assertThat(rules.ruleFor(new ItemId("char_a"), 5)).contains(
                new Rule(7, List.of(new CurrencyGrant(STAR, 10)), List.of(new CurrencyGrant(STAR, 25))));
        // the override replaces on_maxed and keeps the rest of the 5★ rule
        assertThat(rules.ruleFor(new ItemId("char_aria"), 5)).contains(
                new Rule(7, List.of(new CurrencyGrant(STAR, 10)), List.of(new CurrencyGrant(STAR, 40))));
        assertThat(rules.ruleFor(new ItemId("char_x"), 3)).isEmpty();
        assertThat(config.acquisitionRules().get("acq_weapon").ruleFor(new ItemId("wpn_3a"), 3).orElseThrow().onDuplicate()).isEmpty();
        assertThat(rules.contentHash()).hasSize(64).isEqualTo(Examples.load().acquisitionRules().get("acq_character").contentHash());
    }

    @Test
    void grantSourcesLoad() {
        GrantSourceDef admin = config.grantSources().get("admin_grant");
        assertThat(admin.type()).isEqualTo("admin_grant");
        assertThat(admin.approvalAbove()).containsEntry("premium", 10_000L);
        assertThat(admin.requires()).containsExactlyInAnyOrder("reason", "ticket_ref");
        GrantSourceDef quests = config.grantSources().get("service:quest-server");
        assertThat(quests.type()).isEqualTo("service");
        assertThat(quests.allowed()).containsExactly("exchange_star", "item:wpn_3*");
        assertThat(quests.maxPerPlayerPerDay()).containsEntry("exchange_star", 5_000L);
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
    void ruleProblems() {
        assertThat(problems("""
                acquisition_rules:
                  acq_test:
                    version: 1
                    by_rarity:
                      high: {}
                      2: { on_maxed: { grant: { currency: exchange_star, amount: 1 } } }
                      3: { max_copies: 2, on_maxed: { convert: false } }
                      4: { on_duplicate: { grant: [{ currency: exchange_star, amount: 1 }, { currency: exchange_star, amount: 2 }] } }
                    overrides:
                      nobody: {}
                      wpn_3a: {}
                """)).containsExactly(
                "test.yaml:5:7: acquisition_rules.acq_test.by_rarity.high: expected a rarity from 0 to 1000, got 'high'",
                "test.yaml:6:22: acquisition_rules.acq_test.by_rarity.2.on_maxed: on_maxed needs max_copies",
                "test.yaml:7:48: acquisition_rules.acq_test.by_rarity.3.on_maxed.convert: copies beyond max_copies are never kept,"
                        + " so convert can only be true; leave out max_copies for no limit",
                "test.yaml:8:76: acquisition_rules.acq_test.by_rarity.4.on_duplicate.grant: grants exchange_star twice; add the amounts up",
                "test.yaml:10:7: acquisition_rules.acq_test.overrides.nobody: unknown item nobody",
                "test.yaml:11:7: acquisition_rules.acq_test.overrides.wpn_3a: item wpn_3a is in category weapon,"
                        + " which does not use acquisition rules acq_test");
    }

    @Test
    void grantSourceProblems() {
        assertThat(problems("""
                grant_sources:
                  lottery: { allowed: [premium] }
                  "service:Shouty": { allowed: [premium] }
                  event:
                    allowed: [premium, "item:**", premium]
                    max_per_grant: { exchange_star: 5 }
                    requires: [mood]
                """)).containsExactly(
                "test.yaml:2:3: grant_sources.lottery: a grant source is named <type> or <type>:<name>, where the type is one of"
                        + " event, login, promo_code, admin_grant, mail, service; got 'lottery'",
                "test.yaml:3:3: grant_sources.service:Shouty: a grant source is named <type> or <type>:<name>, where the type is one of"
                        + " event, login, promo_code, admin_grant, mail, service; got 'service:Shouty'",
                "test.yaml:5:24: grant_sources.event.allowed: expected a currency ID or item:<item ID, prefix* or *>, got 'item:**'",
                "test.yaml:5:35: grant_sources.event.allowed: premium is listed twice",
                "test.yaml:6:22: grant_sources.event.max_per_grant.exchange_star: exchange_star is not in allowed",
                "test.yaml:7:16: grant_sources.event.requires: must be one of reason, ticket_ref, got 'mood'");
    }

    private static List<String> bundleProblems(UnaryOperator<String> edit) {
        List<ConfigSource> sources = Examples.sources().stream()
                .map(s -> s.name().equals("acquisition.yaml") ? new ConfigSource(s.name(), edit.apply(s.text())) : s)
                .toList();
        return BundleChecks.check(ConfigLoader.load(sources)).stream().map(Problem::toString).toList();
    }

    @Test
    void bundleChecksCoverageAndReferences() {
        assertThat(bundleProblems(text -> text
                .replace("      4:\n        max_copies: 7\n        on_duplicate: { grant: { currency: exchange_star, amount: 2 } }\n"
                        + "        on_maxed:     { convert: true, grant: { currency: exchange_star, amount: 5 } }\n", "")
                .replace("acq_cosmetic:", "acq_cosmetics:")
                .replace("currency: cosmetic_token", "currency: cosmetic_coin")
                .replace("\"item:wpn_3*\"", "\"item:wpn_9\""))).containsExactly(
                "acquisition.yaml:5:3: acquisition_rules.acq_character: has no rule for char_m (rarity 4), char_n (rarity 4),"
                        + " char_x (rarity 4), char_y (rarity 4), char_z (rarity 4)",
                "catalog.yaml:6:3: categories.cosmetic: unknown acquisition rules acq_cosmetic",
                "acquisition.yaml:28:3: acquisition_rules.acq_cosmetics: grants unknown currency cosmetic_coin",
                "acquisition.yaml:47:3: grant_sources.service:quest-server: allows unknown item wpn_9");
    }
}
