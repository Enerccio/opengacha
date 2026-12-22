package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.config.CampaignDef.Kind;

/** Mail campaigns, promo campaigns and drop types (design §11). */
class CampaignConfigTest {

    @Test
    void theExamplesLoadAndSurviveStorage() {
        LoadedConfig config = Examples.load();
        assertThat(config.campaigns()).extracting(CampaignDef::id).containsExactly("outage-2027-01-12", "launch-stream-2027", "partner-giveaway");
        for (CampaignDef campaign : config.campaigns()) {
            CampaignDef read = CampaignDef.parse(campaign.kind(), campaign.id(), campaign.canonical());
            assertThat(read).usingRecursiveComparison().ignoringFields("location").isEqualTo(campaign);
            assertThat(read.contentHash()).isEqualTo(campaign.contentHash());
        }
        DropTypesDef drops = config.dropTypes();
        assertThat(DropTypesDef.parse(1, drops.canonical()).types()).isEqualTo(drops.types());
        assertThat(drops.type("chest_common").orElseThrow().abandonAfter()).isEqualTo(Duration.ofMinutes(10));
        assertThat(config.onlyCampaigns()).isFalse();
    }

    private static LoadedConfig load(String yaml) {
        return ConfigLoader.load(new ConfigSource("t.yaml", yaml));
    }

    private static List<String> problems(String yaml) {
        return assertThatExceptionOfType(InvalidConfigException.class).isThrownBy(() -> load(yaml))
                .actual().problems().stream().map(Problem::toString).toList();
    }

    @Test
    void campaignsCanStandAlone() {
        LoadedConfig config = load("""
                mail_campaign:
                  id: hello
                  title: Hello
                  target: { regions: [asia], account_classes: [TESTER], players: ["281474976710657"] }
                  claim_window: { until: "2027-02-01T00:00:00Z" }
                ---
                promo_campaign: { id: hello, type: shared, code: " star-launch ", reward: [{ item: x, amount: 2 }], valid: { to: "2027-02-01T00:00:00Z" } }
                """);
        assertThat(config.onlyCampaigns()).isTrue();
        assertThat(config.campaigns()).extracting(CampaignDef::kind).containsExactly(Kind.MAIL, Kind.PROMO_CODE);
        assertThat(config.campaigns().getLast().promo().code()).isEqualTo("STARLAUNCH");
    }

    @Test
    void wrongCampaigns() {
        String promo = "promo_campaign: { id: a, valid: { to: \"2027-02-01T00:00:00Z\" }, ";
        String reward = "reward: [{ currency: x, amount: 1 }], ";
        assertThat(problems(promo + reward + "type: shared, code: ab }")).singleElement().asString().contains("4 to 32");
        assertThat(problems(promo + reward + "type: unique }")).singleElement().asString().contains("'codes'");
        assertThat(problems(promo + "type: shared, code: ABCD, reward: [{ amount: 1 }] }")).singleElement().asString().contains("either a currency or an item");
        assertThat(problems(promo + reward + "type: shared, code: ABCD, source: mail }")).singleElement().asString().contains("uses the grant source promo_code");
        assertThat(problems("mail_campaign: { id: A, title: x, claim_window: { until: \"2027-02-01T00:00:00Z\" } }")).singleElement().asString().contains("starts with a letter");
        assertThat(problems("mail_campaign: { id: a, title: x, claim_window: { from: \"2027-03-01T00:00:00Z\", until: \"2027-02-01T00:00:00Z\" } }"))
                .singleElement().asString().contains("ends before it starts");
        assertThat(problems("mail_campaign: { id: a, title: x, target: { players: [\"9999999999999999999\"] }, claim_window: { until: \"2027-02-01T00:00:00Z\" } }"))
                .singleElement().asString().contains("player ID");
    }

    @Test
    void wrongDrops() {
        String start = "drop_types: { version: 1, types: { a: { ";
        assertThat(problems(start + "on_abandon: expire } } }")).singleElement().asString().contains("abandon_after");
        assertThat(problems(start + "on_abandon: persist, abandon_after: 5m } } }")).singleElement().asString().contains("never abandoned");
        assertThat(problems(start + "on_abandon: mail, abandon_after: 5m } } }")).singleElement().asString().contains("'mail'");
        assertThat(problems(start + "on_abandon: expire, abandon_after: 5 } } }")).singleElement().asString().contains("duration");
        LoadedConfig unknown = load(start + "on_abandon: persist, loot: [{ rewards: [{ currency: nope, amount: 1 }] }] } } }");
        assertThat(BundleChecks.check(unknown)).singleElement().asString().contains("unknown currency nope");
    }
}
