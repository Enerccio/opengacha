# opengacha-payments

Real-money purchases (design §12): checking receipts with the platform stores, crediting each
purchase once, and taking currency back after refunds and chargebacks.

## Products

What a purchase grants is configuration, `store_products`, versioned as one list:

```yaml
store_products:
  version: 1
  products:
    gems_330:
      store_ids: { apple: com.example.game.gems330, google: gems_330, web: gems_330 }
      grants: { premium_paid: 300, premium_free: 30 }
```

Grants are written as funding sources: exactly one `<premium currency>_paid`, plus optional
bonuses (`<premium currency>_free`, or the ID of another currency). The highest version is in
force; a late receipt for a product that is gone is credited as the last version that had it says.

## Stores

| Platform | Receipt | Checked by | Refunds arrive as |
|---|---|---|---|
| `apple` | StoreKit 2 signed transaction (`jwsRepresentation`) | Apple's signature and certificate chain, locally | App Store Server Notifications V2, `REFUND` |
| `google` | the purchase's original JSON | the Play Developer API, as a service account | Real-time developer notifications (authenticated Pub/Sub push), voided purchases |
| `web` | a message signed by your web shop | HMAC-SHA256 with a shared secret (`WebVerifier`) | the same kind of message |

A store is enabled by configuring it under `opengacha.payments` (see the server's
`application.yml`); none is by default. `fake-stores: true` believes any receipt, for development
and tests only.

What the client must do:

- **Name the player when buying**, so nobody else can redeem the receipt: `appAccountToken` for
  Apple (a UUID whose low 64 bits are the player ID), `obfuscatedAccountId` for Google (the player
  ID). A receipt without one goes to the first account that sends it.
- **Finish or consume the purchase only after the server has credited it.** Sending a receipt again
  is safe. Google refunds purchases nobody consumes or acknowledges within three days.

## Crediting

`Payments.credit(tx, platform, purchase)` creates a paid lot (`iap:<purchase_id>`) and free lots
for bonuses (`iap:<purchase_id>:bonus`), once per store transaction, also under concurrent
requests and across accounts. The lot's exact price is on `store_purchase`, if the store reports it
(Google's API does not). Buying is never blocked, neither by a debt nor on a disabled account that still
has a session.

## Refunds

`Refunds.receive` stores a verified notification and the store gets its answer; `processDue` handles
it in the background, once, retrying failures. A refund that arrives before its receipt waits up to
30 days, and the receipt is refused meanwhile.

1. What is **unspent** of the purchase is removed (`REFUND`).
2. What was **spent** becomes a `debt` in that currency (or, with `mode: flag_only`, is let go and
   the account flagged). Expired currency is not owed. Items are never taken back; `trace` lists
   what the purchase paid for.
3. Currency the player holds or receives **pays the debt down** first (`debt_covered_by`), as a spend
   with source `DEBT`. Until it is covered, `block_while_negative` applies: `pull`,
   `spend_premium`, `exchange_shop`.
4. Refunds within `incident_window` of an incident's first belong to that incident. A purchase made
   after the debt began always opens a new one.
5. `grace_period` (off by default) starts once per debt; more refunds don't extend it.
   `runGrace` warns before it ends, then applies `on_grace_expired`.
6. `repeat` and `during_debt` flag or disable the account. By default accounts are only ever flagged.

Partial refunds are never clawed back automatically: the account is flagged for an admin. Every step
is recorded in `refund_log`, account changes also in `account_change`. The defaults are
`RefundPolicy.DEFAULT`; every setting is listed in the server's `application.yml`.

## HTTP API (opengacha-server)

| Request | Returns |
|---|---|
| `POST /payments/{platform}/receipts {receipt}` | What was granted, and how much of it went to a debt; `replayed` if it had been credited before |
| `POST /payments/{platform}/notifications` | 204; for the stores, open but signed |
| `GET /me/debt` | Debts, what they block, the deadline (`grace_ends_at`) and `ending_soon` |

`GET /me/wallet` shows each currency's `debt` too. A blocked action answers 403 with code `in_debt`,
a disabled account 403 with `account_disabled`, and a store that can't be reached 503 with
`unavailable`.
