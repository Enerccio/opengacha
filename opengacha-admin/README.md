# opengacha-admin

What operators need on top of the domain modules: the catalog overview, finding players, grants with limits and a second person, and checks on the running game.

- **`AdminGrants`** makes grants (`admin_grant`) and sends mail (`mail`). An admin acts alone within the limits of their role and the grant source's `approval_above`. For more they propose it, and a second admin's approval carries it out. What the source would never allow is refused at once. Attachments count towards the limit when the mail is sent.
- **`RateChanges`** gives a published banner another rate table version, now or later. One admin asks and a second one approves; rates that are worse for players also need a confirmation.
- **`StaffUsers`** are admins with a password in the database. A second admin approves whatever gives somebody access; see [docs/staff-login.md](../docs/staff-login.md).
- **`RateMonitor`** compares pulls with the published odds. Each pull is compared with the odds it had, given the player's pity, so a new banner does not look wrong just because nobody has reached pity yet. The result is in standard deviations.
- **`Backlog`** counts work the background jobs should have done by now.

## Admin API (opengacha-server)

Requests to `/admin` carry `Authorization: Bearer <token>`. The token is one from the configuration below, or comes from another [staff login](../docs/staff-login.md). Every role may read everything.

| Role | May also |
|---|---|
| `VIEWER` | nothing |
| `SUPPORT` | grant and send mail within its limits, propose, change accounts |
| `CATALOG` | import, approve, reject, publish and pause; run campaigns |
| `ADMIN` | all of that, and approve proposals |

```yaml
opengacha:
  admin:
    users:
      alice: { token-sha256: [9f86d0...], roles: [ADMIN] }   # printf %s "$TOKEN" | shasum -a 256
      sam: { token-sha256: [60303a...], roles: [SUPPORT] }
    limits:                                  # per admin, over all players, in 24 hours
      support: { premium: 1000, "[item:*]": 5 }
```

A role without limits has none beyond the grant source's policy. A role with limits can only propose what is not listed. The name counts as the person: approvals need two different names, so use the same name for someone here and in the console.

| Request | Does |
|---|---|
| `POST /admin/sessions {name, password}` | A bearer token, for database users and Active Directory; `POST /admin/sessions/end` ends it |
| `POST /admin/password {name, password, new_password}` | Sets a database user's password, with the current one or a setup code |
| `GET /admin/me` | Your name, roles and limits |
| `POST /admin/catalog/import {files: [{name, content}]}` | Imports a whole bundle |
| `GET /admin/catalog/{kind}` | Versions. Kinds: `rate_table`, `banner`, `shop`, `price_catalog`, `jurisdiction_policies`, `drop_types` |
| `POST /admin/catalog/{kind}/approve\|reject\|publish {id, version, confirmation?}` | The lifecycle; banners have no `version`, documents no `id` |
| `GET /admin/banners/{id}/regions` | A published banner in each region |
| `POST /admin/banners/{id}/pause\|resume\|reschedule {region, reason, starts_at?, ends_at?}` | The kill switch, and the schedule |
| `POST /admin/banners/{id}/rates {region, rate_table, version, reason, effective_from?}` | Asks for other rates on a published banner |
| `GET /admin/rate-changes?all=`, `POST /admin/rate-changes/{id}/approve\|reject {confirmation?, reason?}` | The second person's part; `CATALOG` is enough |
| `GET /admin/campaigns/{mail\|promo_code}` | Campaigns and how often they were used |
| `POST /admin/campaigns/{kind}/{id}/approve\|reject\|publish\|cancel {reason?}` | The lifecycle |
| `POST /admin/campaigns/promo_code/{id}/codes {count}` | Single-use codes, shown once |
| `GET /admin/players?q=`, `GET /admin/players/{id}` | Find a player; account, balances and pity |
| `GET /admin/players/{id}/{part}` | `ledger`, `items`, `pulls`, `purchases`, `store_purchases`, `mail`, `drops`, `account_changes` |
| `POST /admin/players/{id}/account {reason, account_class?, jurisdiction?, age_status?, guardian_consent?, disabled?, flagged?}` | Changes what is given |
| `POST /admin/players/{id}/grants {source_ref, items, reason?, ticket_ref?, propose?}` | Grants, or proposes with `"propose": true` |
| `POST /admin/players/{id}/mail {source_ref, title, body?, items?, expires_at?, reason?, propose?}` | The same for mail |
| `GET /admin/proposals?all=`, `POST /admin/proposals/{id}/approve\|reject` | The second person's part. Anyone may take back their own |
| `GET /admin/staff`, `POST /admin/staff/{name}/disable {reason}` | Database users; only for `ADMIN` |
| `POST /admin/staff-changes {action, name, roles?, reason}` | Asks to `create`, `enable`, change `roles` or `reset_password` |
| `GET /admin/staff-changes?all=`, `POST /admin/staff-changes/{id}/approve\|reject` | The second person's part. Approving a new user or a reset returns the setup code, once |
| `GET /admin/events?player_id=&type=&actor=&audit=&before=` | The event log, newest first |
| `GET /admin/events/sinks`, `GET /admin/rates` | Receivers of events; pulls against their odds, as this server last measured them |

`source_ref` makes grants and mail safe to repeat. Don't expose `/admin` or `/actuator` to the internet.

## Monitoring

Metrics are at `/actuator/metrics` and, for Prometheus, `/actuator/prometheus`. Both need an admin token.

| Metric | Tags | Watch for |
|---|---|---|
| `opengacha.events` | `type` | everything that happens, such as `drop_collected` or `refund_flagged` per hour |
| `opengacha.events.waiting`, `.waiting.age` | `sink` | growing: a receiver is down |
| `opengacha.overdue` | `work`: `expired_lots`, `refunds`, `abandoned_drops`, `grant_proposals`, `rate_changes`, `staff_changes` | growing: a job is stuck or runs nowhere |
| `opengacha.rates.deviation` | `rate_table`, `rarity` | beyond ±6: the odds and the pulls disagree |
| `opengacha.reconciliation.mismatches` | | anything but 0 |

```yaml
opengacha:
  monitoring:                    # 0 switches a check off on this server
    interval: 1m                 # queues
    rate-interval: 10m
    rate-window: 24h
    rate-alert: 6                # standard deviations that make it an error in the log
    reconciliation-interval: 1d  # reads the whole ledger
```
