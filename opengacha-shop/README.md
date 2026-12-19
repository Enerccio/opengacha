# opengacha-shop

Exchange shops (design §8.5): offers bought with a currency such as spark points, stars or
duplicate currency, with per-player limits and availability windows.

```yaml
shop:
  id: exchange_shop
  version: 1
  offers:
    - id: spark_featured
      items_from: { banner: limited_aria_2027_01, rarity: 5 }   # the player picks one featured item
      price: { currency: spark_limited, amount: 200 }
      limit: { per_player: 1 }
      available: { while_banner_live: limited_aria_2027_01 }
    - id: star_standard_5
      item: char_a                                              # count: n for several copies
      price: { currency: exchange_star, amount: 180 }
      limit: { per_player: 1, reset: monthly }
      available: { from: "2027-01-01T00:00:00Z", to: "2027-07-01T00:00:00Z" }
    - id: dust_ticket
      grant: { currency: ticket_limited, amount: 1 }            # granted as free currency
      price: { currency: exchange_dust, amount: 300 }
      limit: { per_player: 5, reset: daily }
```

- **Goods:** exactly one of `item`, `items_from` or `grant`. `items_from` offers the featured
  items, at `rarity` (by default the highest tier that has any), of the rate table the banner is
  bound to in the player's region when they buy, so it follows a rebinding.
- **Limits** count per shop and offer, across versions, so a price change does not reset them.
  `reset` is `never` (the default), `daily`, `weekly` (Monday) or `monthly`, each at the region's
  daily reset time in the region's timezone.
- **Availability:** every condition given must hold: `from` (inclusive), `to` (exclusive), and
  `while_banner_live` (the banner is live, not merely published, in the player's region).
- **Versions:** shops follow the rate table lifecycle. Import makes a draft, a second person
  approves it (`ShopVersions.approve`) and publishing freezes it. The highest published version
  is the one in force. A changed published version is refused on import: give the change a new
  version.

## Buying

`Shops.buy(tx, shop, offer, choice, quantity)` runs in the caller's transaction under the
player's lock, all or nothing:

1. the offer of the version in force, its availability and the player's limit in the current period;
2. payment through the wallet, in the price currency's spend order (`SourceType.SHOP`);
3. the goods: each copy through `Inventory.acquire`, so a duplicate or a copy past `max_copies`
   converts as one from a pull would; currency as a free `SHOP` lot;
4. a `shop_purchase` row and the limit count.

Ledger entries and acquisitions carry `shop:<purchase_id>`. Idempotency is the caller's, as for
pulls: the server wraps the purchase in `IdempotencyStore`.

## HTTP API (opengacha-server)

| Request | Returns |
|---|---|
| `GET /shops` | Every shop in force with its offers: goods (and the items to choose from), price, availability, limit and what remains of it |
| `POST /shops/{shop_id}/buy {offer_id, item?, quantity?, idempotency_key}` | The payment and what was received, with each copy's acquisition outcome |
| `GET /me/purchases?limit=100` | Purchase history, newest first, at most 500 |
