package org.opengacha.catalog;

import static org.opengacha.persistence.jooq.Tables.SHOP_OFFER;

import java.util.ArrayList;
import java.util.List;
import org.jooq.DSLContext;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.ShopDef;
import org.opengacha.config.yaml.Location;
import org.opengacha.persistence.jooq.tables.records.ShopOfferRecord;

/** Shop offers to and from their rows. */
final class ShopRows {

    private ShopRows() {}

    static void insertOffers(DSLContext dsl, ShopDef shop) {
        int position = 0;
        for (ShopDef.Offer offer : shop.offers()) {
            ShopOfferRecord row = dsl.newRecord(SHOP_OFFER);
            row.setShopId(shop.id());
            row.setVersion(shop.version());
            row.setOfferId(offer.id());
            row.setPosition(++position);
            switch (offer.goods()) {
                case ShopDef.Goods.Item item -> {
                    row.setItemId(item.item().value());
                    row.setItemCount(item.count());
                }
                case ShopDef.Goods.Featured featured -> {
                    row.setFeaturedBannerId(featured.banner().value());
                    row.setFeaturedRarity(featured.rarity() == null ? null : featured.rarity().shortValue());
                }
                case ShopDef.Goods.Currency currency -> {
                    row.setGrantCurrencyId(currency.currency().value());
                    row.setGrantAmount(currency.amount());
                }
            }
            row.setPriceCurrencyId(offer.price().currency().value());
            row.setPriceAmount(offer.price().amount());
            if (offer.limit() != null) {
                row.setLimitPerPlayer(offer.limit().perPlayer());
                row.setLimitReset(offer.limit().reset().name());
            }
            row.setAvailableFrom(Db.atOrNull(offer.available().from()));
            row.setAvailableTo(Db.atOrNull(offer.available().to()));
            row.setWhileBannerLive(offer.available().whileBannerLive() == null ? null : offer.available().whileBannerLive().value());
            row.insert();
        }
    }

    static ShopDef read(DSLContext dsl, String shopId, int version) {
        List<ShopDef.Offer> offers = new ArrayList<>();
        for (ShopOfferRecord row : dsl.selectFrom(SHOP_OFFER)
                .where(SHOP_OFFER.SHOP_ID.eq(shopId), SHOP_OFFER.VERSION.eq(version))
                .orderBy(SHOP_OFFER.POSITION)
                .fetch()) {
            ShopDef.Goods goods;
            if (row.getItemId() != null) {
                goods = new ShopDef.Goods.Item(new ItemId(row.getItemId()), row.getItemCount());
            } else if (row.getFeaturedBannerId() != null) {
                goods = new ShopDef.Goods.Featured(new BannerId(row.getFeaturedBannerId()),
                        row.getFeaturedRarity() == null ? null : row.getFeaturedRarity().intValue());
            } else {
                goods = new ShopDef.Goods.Currency(new CurrencyId(row.getGrantCurrencyId()), row.getGrantAmount());
            }
            ShopDef.Limit limit = row.getLimitPerPlayer() == null ? null
                    : new ShopDef.Limit(row.getLimitPerPlayer(), ShopDef.Reset.valueOf(row.getLimitReset()));
            ShopDef.Availability available = new ShopDef.Availability(
                    row.getAvailableFrom() == null ? null : row.getAvailableFrom().toInstant(),
                    row.getAvailableTo() == null ? null : row.getAvailableTo().toInstant(),
                    row.getWhileBannerLive() == null ? null : new BannerId(row.getWhileBannerLive()));
            offers.add(new ShopDef.Offer(row.getOfferId(), goods,
                    new ShopDef.Price(new CurrencyId(row.getPriceCurrencyId()), row.getPriceAmount()), limit, available,
                    Location.NONE));
        }
        return new ShopDef(shopId, version, offers, Location.NONE);
    }
}
