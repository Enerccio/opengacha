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
