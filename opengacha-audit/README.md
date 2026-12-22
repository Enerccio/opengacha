# opengacha-audit

What happened, for the outside: every change records an event in its own transaction, and the events are then delivered to receivers such as an analytics pipeline (design §14).

```java
Events.of(clock, "mail_claimed").player(tx).ref(mailId).with("grant_id", grantId).record(tx.dsl());
```

- **With the change or not at all.** The event is a row written by the same transaction.
- **At least once, in order.** `EventPublisher` gives committed events a position and delivers them in that order. After a failure the same events come again, so receivers must drop repeats by `id`. Events of one player keep the order they happened in.
- **Several servers** can run the publisher. A sink is leased while it is being delivered to, and one that fails is retried after a growing pause (at most 5 minutes) without holding up the others.
- **Audit events** are operators' changes to the catalog, campaigns, accounts and grants. They are kept for good; the others are deleted once they are old and delivered. The tables they describe are permanent either way.
- **No personal data:** IDs and amounts, no names. Of an account's age, consent or country an event only says that it changed. Reasons typed by operators are included for catalog and campaign changes.

## Events

| Type | When |
|---|---|
| `account_created`, `account_changed` | accounts |
| `pulls_made` | once per batch, with every roll |
| `item_acquired` | every copy, with new / duplicate / maxed_converted |
| `grant_made`, `mail_sent`, `mail_claimed`, `promo_code_redeemed` | rewards |
| `drop_opened`, `drop_claimed`, `drop_collected`, `drop_mailed`, `drop_expired` | drops: picked up, or what became of those left behind |
| `shop_purchase_made`, `store_purchase_credited` | purchases |
| `refund_*` | the steps of a refund, such as `refund_flagged` |
| `currency_expired`, `currency_scope_ended` | currency that ran out |
| `catalog_imported`, `catalog_changed`, `banner_region_changed`, `banner_rates_bound` | the catalog |
| `campaign_changed`, `promo_codes_generated`, `grant_proposal_changed`, `rate_change_changed`, `staff_change_changed`, `staff_user_changed` | live operations |

## Server

```yaml
opengacha:
  events:
    interval: 5s                 # how often this server delivers; 0 to not do it here
    retention: 30d               # for events that are not audit events
    log: false                   # one JSON object per event, to the logger opengacha.events
    webhooks:
      analytics:
        url: https://analytics.example.com/opengacha
        secret: ...              # at least 32 characters; keep it out of the repository
        types: [pulls_made]      # all if omitted
        timeout: 10s
```

A webhook gets `POST {"events": [{"id", "position", "type", "at", "player_id", "region_id", "actor", "audit", "ref", "data"}]}` with up to 500 events. The header `X-OpenGacha-Signature: t=<unix seconds>,v1=<hex>` holds HMAC-SHA-256 of `<t>.<body>`; check it, and refuse old timestamps. Any 2xx answer means the events arrived. A receiver that keeps refusing blocks its own queue, which shows as `opengacha.events.waiting`. A new receiver starts with the events from then on. When you remove or rename one, its row in `event_sink` stays but is ignored.

For anything else, such as Kafka, add an `EventSink` bean.
