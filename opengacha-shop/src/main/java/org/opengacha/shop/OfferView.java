package org.opengacha.shop;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.ShopDef;

/**
 * An offer as one player sees it now.
 *
 * @param version the shop version in force
 * @param available whether it can be bought now
 * @param choices the items the player picks one of, for a featured-items offer; empty otherwise
 * @param remaining purchases left in the current limit period; null for no limit
 */
public record OfferView(String shopId, int version, ShopDef.Offer offer, boolean available, List<ItemId> choices,
        @Nullable Integer remaining) {

    public OfferView {
        choices = List.copyOf(choices);
    }
}
