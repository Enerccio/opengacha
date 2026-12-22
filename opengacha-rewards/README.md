# opengacha-rewards

The single grant path for currency and items from outside gameplay: promo codes, admin grants,
mail and compensation, events, other game services (design §11.4).

```java
Grants grants = new Grants(clock, wallet, inventory);
grants.grant(tx, GrantRequest.of("mail", "mail-2027-01-maintenance", actor,
        GrantLine.currency("premium", 300), GrantLine.item("char_aria", 1)));
grants.grant(tx, GrantRequest.of("admin_grant", "case-4711", operator, GrantLine.currency("premium", 3000))
        .because("lost purchase", "T-4711")
        .approvedBy(lead));
```

## Grant sources

Every grant names a source, and each source has a policy in the game config:

```yaml
grant_sources:
  promo_code:
    allowed: [premium, exchange_star, "item:*"]
    max_per_grant: { premium: 1000 }
  admin_grant:
    allowed: [premium, exchange_star, spark_limited, "item:*"]
    approval_above: { premium: 10000 }        # a second person must approve
    requires: [reason, ticket_ref]
  service:quest-server:
    allowed: [exchange_star, "item:mat_*"]
    max_per_player_per_day: { exchange_star: 5000 }
```

- A source ID is `<type>` or `<type>:<name>`, with the type one of `event`, `login`,
  `promo_code`, `admin_grant`, `mail`, `service`. The type becomes the ledger's source type.
- `allowed` lists currency IDs and `item:<id>`, `item:<prefix>*` or `item:*`. Anything else is
  refused (`403`).
- Limits are keyed by an allowed subject and count the currency amount or the item copies that
  match it: `max_per_grant`, `max_per_player_per_day` (the last 24 hours), and `approval_above`
  (above it, `approvedBy` must be set and must not be the actor).
- `requires` makes `reason` and/or `ticket_ref` mandatory.
- **Paid currency is never granted here**: every lot is FREE. Paid lots come only from store
  purchases.
- The catalog keeps each source's current policy in `grant_source` / `grant_source_rule`, and
  every policy change, with who imported it, in the append-only `grant_source_change`. A source
  that is no longer configured is deprecated and refuses grants.

## Behaviour

- **Idempotent** per player, source and reference: a repeat returns `replayed` and changes
  nothing; the same reference with other contents is a `409`.
- **Audited:** the append-only `grant_record` holds actor, approver, reason and ticket;
  `grant_line` holds the contents. Ledger entries and acquisitions carry `grant:<id>`.
- Currency lines are added up per currency and granted through the wallet (caps and overflow
  apply); items go through `Inventory.acquire`, one call per copy.
- Runs under the player's lock, so parallel grants can't overrun a daily limit.

Pulls do not use this path: the pull transaction (Step 9) grants pull rewards and acquisitions
directly, under the pull's own idempotency key.

## Campaigns

`mail_campaign` (below) and `promo_campaign` (opengacha-promo) sections define rewards for many players.
They are stored once, however many players claim. `Campaigns` takes them from DRAFT to APPROVED (by a
second person, whatever the amount) to PUBLISHED, and CANCELLED if something is wrong. What they give is
checked against the grant source on approval and publishing. A campaign has no versions: a correction is
a new campaign. A file that holds only campaigns can be imported by itself and leaves the rest of the
configuration alone.

## Mail

```yaml
mail_campaign:
  id: outage-2027-01-12
  title: "Sorry for the login outage"     # plain text, or a key the client translates
  body: "Please accept this as an apology."
  reason: "Compensation for the login outage"
  incident_ref: INC-0042
  target: { regions: [asia], registered_before: "2027-01-12T18:00:00Z", account_classes: [PLAYER], players: [...] }
  attachments: [{ currency: premium, amount: 300 }]
  claim_window: { until: "2027-02-12T00:00:00Z" }
```

- `Mailbox.inbox` matches a player with the open campaigns when they look; a row per player is written only
  when they claim. `Mailbox.send` mails one player, idempotent per source and reference.
- Attachments are granted **on claim**, once. Before that they are in no balance, and they disappear with
  the claim window. Claiming a mail without attachments dismisses it.
- `MailNotices` writes mail itself: currency about to expire, one per currency and day, and a debt's grace
  period about to end. Texts may use `{amount}`, `{currency}` and `{date}`.

## Chests and world drops

```yaml
drop_types:
  version: 1                              # approved and published like a price catalog
  types:
    chest_common:
      on_abandon: auto_collect            # auto_collect | mail | persist | expire
      abandon_after: 10m
      player_claim: true                  # the client may pick it up; otherwise only the game service
      loot:
        - { weight: 80, rewards: [{ currency: exchange_star, amount: 1 }] }
        - { weight: 20, rewards: [{ currency: exchange_star, amount: 5 }] }
```

- `Drops.open` rolls and stores the contents, so opening again gives the same. Types without `loot` get
  their contents from the game service.
- From then on the drop belongs to the player. It is closed by picking it up, or as `on_abandon` says when the
  game service reports it abandoned or `abandon_after` passes. A row is never deleted.
- At login, drops with `auto_collect` and `mail` are delivered at once. Those that would expire are left, as
  the player may still get back to them.
- A drop that can't be delivered (say, over a daily limit) is logged and tried again an hour later.

## HTTP API (opengacha-server)

| Request | Returns |
|---|---|
| `GET /me/mail` | The inbox, unclaimed first |
| `POST /me/mail/{id}/claim` | The mail, claimed; safe to repeat |
| `GET /me/drops` | Drops waiting to be picked up |
| `POST /me/drops/{id}/claim` | Picks one up, if its type allows the client to |

Other game services use `/internal` with `Authorization: Bearer <token>`. A service named `quest-server` acts
as the grant source `service:quest-server` and nothing else, so its policy limits everything it does.
`source_ref` is required and makes calls safe to repeat.

| Request | Does |
|---|---|
| `POST /internal/grants {player_id, source_ref, items, reason?}` | Grants directly |
| `POST /internal/mail {player_id, source_ref, title, body?, items?, expires_at?}` | Sends mail; limits per day count on claim |
| `POST /internal/drops {player_id, source_ref, type, items?}` | Opens a chest or drops something |
| `GET /internal/drops?player_id=` | What still lies around, for a scene that loads |
| `POST /internal/drops/{id}/claim {player_id}` | Picked up; the service has checked the distance |
| `POST /internal/drops/{id}/abandon {player_id}` | Left behind |

`items` are `{currency, amount}` or `{item, amount}`.

```yaml
opengacha:
  rewards:
    job-interval: 1m                      # abandoned drops and notices; 0 on servers that should not
    services:
      quest-server:
        token-sha256: [9f86d0...]         # printf %s "$TOKEN" | shasum -a 256; two while rotating
    notices:                              # each is off unless configured
      currency-expiring: { lead: 3d, title: "{amount} {currency} expire soon", body: "Use them before {date}." }
      grace-ending: { title: "Your balance is still negative", body: "Please cover it before {date}." }
```

Use long random tokens, and don't expose `/internal` to the internet.
