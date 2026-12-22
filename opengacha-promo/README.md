# opengacha-promo

Promo codes (design §11.9): one code for everyone, or single-use codes.

```yaml
promo_campaign:
  id: launch-stream-2027
  type: shared
  code: STARLAUNCH                   # case, spaces and dashes don't matter
  reward: [{ currency: premium, amount: 500 }]
  limits: { per_player: 1, total: 50_000 }
  valid: { from: "2027-01-01T00:00:00Z", to: "2027-01-31T00:00:00Z" }
  eligibility: { regions: [asia], registered_before: ..., account_classes: [PLAYER], platforms: [APPLE] }

---
promo_campaign:
  id: partner-giveaway
  type: unique
  codes: 1_000                       # at most this many can be generated
  reward: [{ currency: exchange_star, amount: 50 }]
  valid: { to: "2027-06-30T00:00:00Z" }
```

Campaigns have the lifecycle of `Campaigns` in opengacha-rewards: draft, approved by a second person,
published and frozen, cancelled at once if needed. A correction is a new campaign; to use the same
shared code again, cancel the old one first. The grant source is `promo_code`, or `promo_code:<name>`
given as `source`.

- **Single-use codes** have 80 random bits. `PromoCodes.generate` returns them once; only their
  HMAC-SHA-256 with a server key is stored. Changing the key makes every code not yet redeemed
  worthless. Without a key only shared codes work.
- **Redeeming** happens in the player's transaction: window, eligibility, limits, the redemption and the
  grant. If the grant is refused, the code is still good. The total limit is exact under concurrency.
- **Guessing:** only an unknown code answers `404`, and those are counted per player and per address by an
  `AttemptLimiter`. A code that exists but cannot be used is `409`, or `403` if it is not for the account.
- `platforms` relies on what the client reports, so treat it as a convenience, not a barrier.

## Server

`POST /promo/redeem {code, idempotency_key}` returns the campaign and the rewards. Too many wrong
codes give `429 rate_limited` with `retry_after_seconds`.

```yaml
opengacha:
  rewards:
    promo-codes:
      key: ...                       # secret, at least 32 characters; keep it out of the repository
      wrong-per-player: 10
      wrong-per-address: 100
      window: 15m
```

Behind a proxy, set Spring Boot's `server.forward-headers-strategy`; otherwise every player shares the
proxy's address, and its limit.
