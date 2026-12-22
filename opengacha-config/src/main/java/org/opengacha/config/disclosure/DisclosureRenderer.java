package org.opengacha.config.disclosure;

import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Writes a disclosure as JSON or Markdown. */
public final class DisclosureRenderer {

    private static final JsonMapper JSON = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    private DisclosureRenderer() {}

    /** The API shape of design §7.5, with snake_case keys. */
    public static String json(Disclosure disclosure) {
        return JSON.writeValueAsString(disclosure) + "\n";
    }

    public static String markdown(Disclosure disclosure) {
        StringBuilder out = new StringBuilder();
        out.append("# Odds: ").append(disclosure.rateTable()).append(" v").append(disclosure.version()).append("\n\n");
        out.append("Generated from the rate table itself. Content hash: `").append(disclosure.contentHash()).append("`\n\n");

        out.append("## Rates by rarity\n\n");
        out.append("| Rarity | Base rate | Long-run rate with pity | Soft pity | Hard pity | Featured share | Guarantee |\n");
        out.append("|---|---|---|---|---|---|---|\n");
        for (Disclosure.TierOdds tier : disclosure.tiers()) {
            out.append("| ").append(tier.rarity()).append("★ | ")
                    .append(percent(tier.basePpm())).append(" | ")
                    .append(percent(tier.consolidatedPpm()))
                    .append(tier.consolidatedMarginPpm() == null ? "" : " ± " + percent(tier.consolidatedMarginPpm()))
                    .append(" | ")
                    .append(tier.softPityStart() == null ? "–" : "from pull " + tier.softPityStart()
                            + (tier.softPityStepPpm() == null ? "" : ", +" + percent(tier.softPityStepPpm()) + " per pull"))
                    .append(" | ")
                    .append(tier.hardPity() == null ? "–" : "pull " + tier.hardPity()).append(" | ")
                    .append(tier.featuredSharePpm() == null ? "–" : percent(tier.featuredSharePpm())).append(" | ")
                    .append(tier.guaranteeAfterLosses() == null ? "–" : "featured after " + tier.guaranteeAfterLosses()
                            + (tier.guaranteeAfterLosses() == 1 ? " miss" : " misses"))
                    .append(" |\n");
        }
        for (Disclosure.TierOdds tier : disclosure.tiers()) {
            Integer points = tier.targetAfterPoints();
            if (points != null) {
                out.append("\nYou can choose one of the featured ").append(tier.rarity()).append("★ items as your target. After ").append(points)
                        .append(points == 1 ? " other result" : " other results").append(" of this rarity, the next one is your target. ")
                        .append("Choosing another target starts the count again.\n");
            }
        }
        out.append("\nThe long-run rate counts pity: it is the share of all pulls that give this rarity over many pulls.\n\n");
        Disclosure.Simulation simulation = disclosure.simulation();
        if (simulation != null) {
            out.append("The long-run rates and the pulls to the featured item are **simulated**, not solved exactly: ")
                    .append(simulation.players()).append(" players × ").append(simulation.pullsPerPlayer())
                    .append(" pulls, seed ").append(simulation.seed())
                    .append(". ± is the margin of error at 95 % confidence. Base rates and item chances are exact, and the worst case is proven from hard pity and the guarantee.\n\n");
        }

        Disclosure.FeaturedOdds featured = disclosure.featured();
        if (featured != null) {
            out.append("## Pulls to the featured item\n\n");
            out.append("Starting with no pity: on average ").append(featured.expectedPulls()).append(" pulls; ")
                    .append("half of players by pull ").append(featured.median()).append(", ")
                    .append("90 % by pull ").append(featured.p90()).append(", ")
                    .append("99 % by pull ").append(featured.p99()).append(". ")
                    .append(featured.worstCase() == null ? "There is no upper limit."
                            : "Never more than " + featured.worstCase() + " pulls.")
                    .append("\n\n");
        }

        out.append("## Chance of each item per pull\n\n");
        out.append("Before pity. Exact chance as a fraction, and rounded.\n\n");
        out.append("| Item | Category | Rarity | Featured | From | Chance | Exact |\n");
        out.append("|---|---|---|---|---|---|---|\n");
        for (Disclosure.ItemOdds item : disclosure.items()) {
            out.append("| ").append(item.item()).append(" | ").append(item.category()).append(" | ")
                    .append(item.rarity()).append("★ | ").append(item.featured() ? "yes" : "").append(" | ")
                    .append(String.join(", ", item.sources())).append(" | ")
                    .append(percent(item.ppm())).append(" | ")
                    .append(item.numerator()).append("/").append(item.denominator()).append(" |\n");
        }

        for (Disclosure.SecondaryOdds secondary : disclosure.secondaryRolls()) {
            out.append("\n## Extra roll: ").append(secondary.rateTable()).append(" v").append(secondary.version()).append("\n\n");
            out.append("Free. Happens when: ").append(secondary.trigger()).append(" (")
                    .append(percent(secondary.triggerPpm())).append(" of pulls in the long run).\n\n");
            out.append("| Item | Category | Rarity | Chance per extra roll | Chance per pull |\n");
            out.append("|---|---|---|---|---|\n");
            for (Disclosure.SecondaryItemOdds item : secondary.items()) {
                out.append("| ").append(item.item()).append(" | ").append(item.category()).append(" | ")
                        .append(item.rarity()).append("★ | ").append(percent(item.perRollPpm())).append(" | ")
                        .append(percent(item.perPullPpm())).append(" |\n");
            }
        }

        List<Disclosure.RewardLine> rewards = disclosure.pullRewards();
        if (!rewards.isEmpty()) {
            out.append("\n## Rewards per pull\n\n");
            out.append("| Group | Applies | When | Reward |\n");
            out.append("|---|---|---|---|\n");
            for (Disclosure.RewardLine line : rewards) {
                out.append("| ").append(line.group()).append(" | ").append(line.applies()).append(" | ")
                        .append(line.when()).append(" | ").append(line.reward()).append(" |\n");
            }
        }
        return out.toString();
    }

    /** Parts per million as a percentage with four decimals, e.g. 6000 → 0.6000 %. */
    static String percent(@Nullable Integer ppm) {
        if (ppm == null) {
            return "–";
        }
        return ppm / 10_000 + "." + String.format("%04d", ppm % 10_000) + " %";
    }
}
