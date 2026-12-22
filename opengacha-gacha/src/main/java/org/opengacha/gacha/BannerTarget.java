package org.opengacha.gacha;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.ItemId;

/**
 * What a player may aim at on a banner, and what they do aim at.
 *
 * @param target the chosen item; null if none, or if the banner does not offer it
 * @param choices empty if the banner has no targets
 */
public record BannerTarget(BannerId banner, @Nullable ItemId target, List<Choice> choices) {

    /**
     * @param items one of these can be chosen
     * @param points how many results so far were not the target
     * @param pointsToGuarantee with this many, the next result here is the target
     */
    public record Choice(List<ItemId> items, int points, int pointsToGuarantee) {
        public Choice {
            items = List.copyOf(items);
        }
    }

    public BannerTarget {
        choices = List.copyOf(choices);
    }
}
