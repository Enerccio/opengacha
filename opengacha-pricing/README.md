# opengacha-pricing

What in-game prices are worth in real money, and what a player's jurisdiction lets them do (design
§13). Everything is always computed; policies only decide what players see and what is enforced.

## Price catalog

```yaml
price_catalog:
  version: 1
  default_currency: EUR
  leftover_warning_percent: 20
  packs:                              # the IDs of store_products
    gems_60:  { prices: { apple: { EUR: 99, USD: 99 }, google: { EUR: 99 } } }
    gems_330: { prices: { apple: { EUR: 499, USD: 499 }, google: { EUR: 499 } } }
    starter_pack: { promotional: true, prices: { apple: { EUR: 199 } } }
```

Prices are in minor units, taxes included. Promotional packs are never the basis of an estimate, so
wherever a currency is sold it needs a pack that is not promotional, and one in the default
currency. Versions are drafts that a second person approves and publishes (`CatalogDocuments`); the
highest published one is in force. A version keeps its own copy of what each pack grants, so changing
a product's grants needs a new price catalog version too.

## Estimates

`PriceBook` holds exact unit prices for one platform and real currency, and rounds only the final amount,
half up.

- **Paid currency:** `no_discount` (default) takes the highest price per paid unit, `smallest_pack` the
  smallest pack's. Bonus units don't count.
- **Other currencies** are followed back through the shop offers that sell them now: a ticket sold for
  160 gems is worth 160 gems. With several offers the highest price counts. A currency that is only
  earned has no price. Configuration with currencies sold for each other in a circle is refused.
- **Which real currency:** what the client says, else the currency of the storefront's country, else of the
  jurisdiction, else the default; the first one that has prices. If the platform is unknown, the
  dearest one counts.

Each pull and shop purchase stores its estimate, the price catalog version and whether the player was
shown it. `BannerCosts` puts the odds in money: average and worst-case cost of the featured item, and
the average cost per rarity. The worst case counts pity only, not a spark exchange that could come sooner.

## Jurisdiction policies

```yaml
jurisdiction_policies:
  version: 1
  policies:
    DEFAULT: { show_money_estimate: optional }       # required | optional | off
    EU:
      show_money_estimate: required
      money_estimate_method: no_discount
      minors:                                        # allowed | disabled_unless_guardian_consent | disabled
        paid_currency: disabled_unless_guardian_consent
        paid_random_rewards: disabled
        unknown_age: adult                           # or minor
      opt_out_paid_random_rewards: true
    NORDIC: { countries: [SE, "NO"], ... }           # a group of your own
```

`PlayerPolicies.terms` decides by the account's jurisdiction, or the storefront's country while that is
unknown; never by the server region. A country's own policy (or its group's) wins over `EU`, `EU` over
`DEFAULT`. With no policies published, nothing is restricted.

| Rule | Effect |
|---|---|
| Paid random rewards not allowed, or the player opted out | Pulls take only free currency. Shops don't sell *currency* for paid currency either, since it could pay for pulls; items are still sold. Refused with `restricted_by_policy` |
| Paid currency not allowed | `can_buy` is false and the client must not offer purchases. A receipt that arrives anyway is credited: it is already paid |
| `show_money_estimate: off` | Estimates are left out of the API, but still stored and shown to admins |

An opt-out stays in force even where a later policy no longer offers it. These are tools for complying,
not legal advice.

## For admins

- `PriceReport`: every pull cost and shop offer on every platform in every currency, for any catalog
  version, with the least currency a player starting from nothing is left with after buying packs
  for it (`Leftovers`), flagged above `leftover_warning_percent`.
- `PurchaseValues`: what a player's purchases were worth. Where the store doesn't report a price
  (Google), it comes from the catalog in force at the time and is marked as derived. `averages` is the
  player's real average unit price. Never shown to players.

## HTTP API (opengacha-server)

Every price in `GET /banners`, `GET /shops` and purchase responses has a `money_estimate` when there is one
to show; pull responses have it per payment, and `GET /banners/{id}/rates` has `costs`. Optional headers
`X-Store-Platform` (`apple`, `google`, `web`) and `X-Price-Currency` (`EUR`) say how the player buys.

| Request | Returns |
|---|---|
| `GET /me/policy` | The policy that applies, whether they may buy paid currency and pay for pulls with it |
| `PATCH /me/policy {paid_random_rewards}` | `false` switches pulls with paid currency off, `true` on again |
| `GET /payments/{platform}/products` | What is on sale, its catalog prices, and `can_buy` |
| `PATCH /me {store_country}` | The storefront's country, which chooses the price currency |
