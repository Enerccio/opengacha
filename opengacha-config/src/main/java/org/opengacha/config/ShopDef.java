package org.opengacha.config;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.yaml.Location;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;

/**
 * An exchange shop (design §8.5): offers bought with a currency, such as spark points or
 * duplicate currency, with per-player limits and availability. Shops are versioned like rate
 * tables: imported as drafts, approved by a second person, then published and frozen; a price
 * change is a new version. The highest published version of a shop is the one in force.
 */
public record ShopDef(String id, int version, List<Offer> offers, Location location) {

    public ShopDef {
        offers = List.copyOf(offers);
    }

    /**
     * One offer.
     *
     * @param goods what one purchase gives
     * @param price what one purchase costs
     * @param limit how many purchases one player may make; null for no limit
     */
    public record Offer(String id, Goods goods, Price price, @Nullable Limit limit, Availability available, Location location) {

        String canonical() {
            return "{\"id\":\"" + id + "\",\"goods\":" + goods.canonical() + ",\"price\":[\"" + price.currency() + "\","
                    + price.amount() + "],\"limit\":" + (limit == null ? "null" : "[" + limit.perPlayer() + ",\""
                    + limit.reset() + "\"]") + ",\"available\":" + available.canonical() + "}";
        }
    }

    /** What an offer gives. */
    public sealed interface Goods {

        String canonical();

        /** Copies of one item. */
        record Item(ItemId item, int count) implements Goods {
            @Override
            public String canonical() {
                return "{\"item\":\"" + item + "\",\"count\":" + count + "}";
            }
        }

        /**
         * One featured item of a banner, chosen by the player: the featured items at {@code rarity}
         * of the rate table the banner is bound to in the player's region when they buy.
         *
         * @param rarity null for the highest rarity that has featured items
         */
        record Featured(BannerId banner, @Nullable Integer rarity) implements Goods {
            @Override
            public String canonical() {
                return "{\"featured\":\"" + banner + "\",\"rarity\":" + rarity + "}";
            }
        }

        /** An amount of a currency, granted as free currency. */
        record Currency(CurrencyId currency, long amount) implements Goods {
            @Override
            public String canonical() {
                return "{\"currency\":\"" + currency + "\",\"amount\":" + amount + "}";
            }
        }
    }

    public record Price(CurrencyId currency, long amount) {}

    /** When a limit starts counting again: never, or at the region's daily reset. */
    public enum Reset {
        NEVER,
        DAILY,
        WEEKLY,
        MONTHLY
    }

    public record Limit(int perPlayer, Reset reset) {}

    /**
     * When an offer can be bought. Every condition given must hold.
     *
     * @param from from this instant on
     * @param to before this instant
     * @param whileBannerLive while this banner is open in the player's region
     */
    public record Availability(@Nullable Instant from, @Nullable Instant to, @Nullable BannerId whileBannerLive) {

        public static final Availability ALWAYS = new Availability(null, null, null);

        String canonical() {
            return "[" + quoted(from) + "," + quoted(to) + "," + quoted(whileBannerLive) + "]";
        }

        private static String quoted(@Nullable Object value) {
            return value == null ? "null" : "\"" + value + "\"";
        }
    }

    public Offer offer(String offerId) {
        return offers.stream().filter(offer -> offer.id().equals(offerId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Shop " + id + " has no offer " + offerId));
    }

    /** The canonical form: what the content hash covers. */
    public String canonical() {
        return offers.stream().map(Offer::canonical).collect(Collectors.joining(",", "[", "]"));
    }

    public String contentHash() {
        return ContentHash.sha256(canonical());
    }

    /**
     * The featured items of a rate table at a rarity, in listed order; empty if that tier has none.
     *
     * @param rarity null for the highest rarity that has featured items
     */
    public static Set<ItemId> featured(RateTable table, @Nullable Integer rarity) {
        for (Tier tier : table.tiers()) {
            if (rarity != null && tier.rarity() != rarity) {
                continue;
            }
            Set<ItemId> items = switch (tier.distribution()) {
                case Distribution.RateUp rateUp -> rateUp.featuredItems();
                case Distribution.Targeted targeted -> targeted.inner().featuredItems();
                default -> Set.of();
            };
            if (!items.isEmpty() || rarity != null) {
                return new LinkedHashSet<>(items);
            }
        }
        return Set.of();
    }
}
