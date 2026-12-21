-- Payments and refunds (design §12): store products, purchases, refund events, incidents, debt,
-- and disabling or flagging accounts.

-- ---------------------------------------------------------------- accounts

alter table player
    add column disabled_at timestamptz,
    add column flagged_at  timestamptz;

comment on column player.disabled_at is 'Set while the account is disabled: it cannot log in or play. account_change has who, when and why.';
comment on column player.flagged_at is 'Set while the account waits for an admin to review it. No effect on the player.';

create index player_flagged_idx on player (flagged_at) where flagged_at is not null;

-- ---------------------------------------------------------------- wallet: refunds and debt

alter table ledger
    drop constraint ledger_reason,
    add constraint ledger_reason check (reason in ('GRANT', 'SPEND', 'EXPIRY', 'SCOPE_END', 'CONVERSION', 'REFUND'));

create table debt (
    player_id   bigint      not null references player,
    region_id   smallint    not null references region,
    currency_id text        not null references currency,
    owed        bigint      not null,
    covered_by  text[]      not null,
    blocks      text[]      not null,
    since       timestamptz not null,
    updated_at  timestamptz not null,
    primary key (player_id, currency_id),
    constraint debt_owed check (owed >= 0),
    constraint debt_covered_by check (covered_by <@ array['PAID', 'FREE'] and 'PAID' = any (covered_by)),
    constraint debt_blocks check (blocks <@ array['PULL', 'SPEND_PREMIUM', 'EXCHANGE_SHOP']),
    constraint debt_player_in_region check ((player_id >> 48) = region_id)
);

comment on table debt is 'Refunded currency that was already spent: the negative part of a balance. balance.amount stays the sum of lots; paying a debt down is a SPEND with source DEBT. owed = 0 once covered.';
comment on column debt.covered_by is 'Which currency pays it down when it is credited, as the refund policy said when the debt was made.';
comment on column debt.blocks is 'What the player cannot do while owed > 0, as the refund policy said when the debt was made.';
comment on column debt.since is 'When the player last went into debt in this currency.';

-- ---------------------------------------------------------------- catalog: store products

create table store_products_version (
    version      integer     primary key,
    content_hash text        not null,
    created_at   timestamptz not null,
    created_by   text        not null,
    constraint store_products_version_positive check (version > 0),
    constraint store_products_hash_format check (content_hash ~ '^[0-9a-f]{64}$')
);

comment on table store_products_version is 'Append-only. Versions of the store product list; the highest is in force.';

create table store_product (
    version    integer not null references store_products_version,
    product_id text    not null,
    primary key (version, product_id),
    constraint store_product_id_format check (product_id ~ '^[a-z][a-z0-9_]{0,63}$')
);

create table store_product_listing (
    version          integer not null,
    platform         text    not null,
    store_product_id text    not null,
    product_id       text    not null,
    primary key (version, platform, store_product_id),
    foreign key (version, product_id) references store_product,
    unique (version, product_id, platform),
    constraint store_product_listing_platform check (platform in ('APPLE', 'GOOGLE', 'WEB'))
);

comment on table store_product_listing is 'Append-only. A product''s ID in each store that sells it.';

create table store_product_grant (
    version     integer not null,
    product_id  text    not null,
    currency_id text    not null references currency,
    kind        text    not null,
    amount      bigint  not null,
    primary key (version, product_id, currency_id, kind),
    foreign key (version, product_id) references store_product,
    constraint store_product_grant_kind check (kind in ('PAID', 'FREE')),
    constraint store_product_grant_amount check (amount > 0)
);

create unique index store_product_one_paid_idx on store_product_grant (version, product_id) where kind = 'PAID';

create trigger store_products_version_append_only before update or delete on store_products_version
    for each row execute function forbid_change();
create trigger store_product_append_only before update or delete on store_product
    for each row execute function forbid_change();
create trigger store_product_listing_append_only before update or delete on store_product_listing
    for each row execute function forbid_change();
create trigger store_product_grant_append_only before update or delete on store_product_grant
    for each row execute function forbid_change();

-- ---------------------------------------------------------------- purchases

create table store_purchase (
    purchase_id          uuid        primary key,
    player_id            bigint      not null references player,
    region_id            smallint    not null references region,
    platform             text        not null,
    store_transaction_id text        not null,
    products_version     integer     not null,
    product_id           text        not null,
    quantity             integer     not null,
    price_minor          bigint,
    price_currency       text,
    sandbox              boolean     not null,
    purchased_at         timestamptz not null,
    credited_at          timestamptz not null,
    foreign key (products_version, product_id) references store_product,
    constraint store_purchase_once unique (platform, store_transaction_id),
    constraint store_purchase_platform check (platform in ('APPLE', 'GOOGLE', 'WEB')),
    constraint store_purchase_quantity check (quantity > 0),
    constraint store_purchase_price check ((price_minor is null) = (price_currency is null) and coalesce(price_minor, 0) >= 0),
    constraint store_purchase_player_in_region check ((player_id >> 48) = region_id)
);

comment on table store_purchase is 'Append-only. A verified store purchase, credited once. Its lots carry source_ref iap:<purchase_id>, bonuses iap:<purchase_id>:bonus.';
comment on column store_purchase.price_minor is 'What the player paid in total, in minor units, if the store reports it. The exact money value of the paid lot.';

create index store_purchase_player_idx on store_purchase (player_id, credited_at desc);
create trigger store_purchase_append_only before update or delete on store_purchase for each row execute function forbid_change();

-- ---------------------------------------------------------------- refunds

create table refund_incident (
    incident_id    bigint      generated always as identity primary key,
    player_id      bigint      not null references player,
    region_id      smallint    not null references region,
    opened_at      timestamptz not null,
    during_debt    boolean     not null,
    made_debt      boolean     not null default false,
    counted        boolean     not null default false,
    grace_state    text        not null default 'NONE',
    grace_ends_at  timestamptz,
    grace_warned_at timestamptz,
    constraint refund_incident_grace check (grace_state in ('NONE', 'RUNNING', 'COVERED', 'EXPIRED', 'CANCELLED')
        and (grace_state = 'NONE') = (grace_ends_at is null)),
    constraint refund_incident_player_in_region check ((player_id >> 48) = region_id)
);

comment on table refund_incident is 'Refunds and chargebacks close together count as one incident (§12).';
comment on column refund_incident.counted is 'Whether it holds an event the repeat rule counts.';

create index refund_incident_player_idx on refund_incident (player_id, opened_at desc);
create index refund_incident_grace_idx on refund_incident (grace_ends_at) where grace_state = 'RUNNING';

create table refund_event (
    event_id             bigint      generated always as identity primary key,
    platform             text        not null,
    notification_id      text        not null,
    store_transaction_id text        not null,
    kind                 text        not null,
    occurred_at          timestamptz not null,
    received_at          timestamptz not null,
    attempts             integer     not null default 0,
    next_attempt_at      timestamptz,
    last_error           text,
    processed_at         timestamptz,
    outcome              text,
    purchase_id          uuid        references store_purchase,
    incident_id          bigint      references refund_incident,
    constraint refund_event_once unique (platform, notification_id),
    constraint refund_event_platform check (platform in ('APPLE', 'GOOGLE', 'WEB')),
    constraint refund_event_kind check (kind in ('REFUND', 'CHARGEBACK', 'PARTIAL_REFUND')),
    constraint refund_event_outcome check ((processed_at is null) = (outcome is null)
        and (outcome is null or outcome in ('REVERSED', 'FLAGGED', 'DUPLICATE', 'UNMATCHED')))
);

comment on table refund_event is 'Refunds and chargebacks as the stores reported them, processed in the background. Only the processing columns change.';
comment on column refund_event.next_attempt_at is 'When to process it (again); null once it is done.';

create index refund_event_due_idx on refund_event (next_attempt_at) where processed_at is null;
create index refund_event_transaction_idx on refund_event (platform, store_transaction_id);
-- a purchase is reversed at most once
create unique index refund_event_reversed_once_idx on refund_event (purchase_id) where outcome = 'REVERSED';

create function refund_event_fixed() returns trigger language plpgsql as $$
begin
    if row(new.event_id, new.platform, new.notification_id, new.store_transaction_id, new.kind, new.occurred_at, new.received_at)
       is distinct from
       row(old.event_id, old.platform, old.notification_id, old.store_transaction_id, old.kind, old.occurred_at, old.received_at)
       or old.processed_at is not null then
        raise exception 'refund event %: what the store reported cannot change, nor can a processed event', old.event_id
            using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger refund_event_fixed before update on refund_event for each row execute function refund_event_fixed();
create trigger refund_event_no_delete before delete on refund_event for each row execute function forbid_change();

create table refund_log (
    log_id      bigint      generated always as identity primary key,
    player_id   bigint      not null references player,
    region_id   smallint    not null references region,
    incident_id bigint      references refund_incident,
    event_id    bigint      references refund_event,
    kind        text        not null,
    currency_id text        references currency,
    amount      bigint,
    created_at  timestamptz not null,
    constraint refund_log_kind check (kind in ('REFUND_RECEIVED', 'REMOVED', 'DEBT_CREATED', 'GRACE_STARTED', 'GRACE_WARNING',
        'GRACE_COVERED', 'GRACE_EXPIRED', 'REPEAT_THRESHOLD', 'INCIDENT_DURING_DEBT', 'FLAGGED', 'DISABLED')),
    constraint refund_log_player_in_region check ((player_id >> 48) = region_id)
);

comment on table refund_log is 'Append-only. Every step of the clawback policy, for audits and for warning the player.';

create index refund_log_player_idx on refund_log (player_id, log_id);
create trigger refund_log_append_only before update or delete on refund_log for each row execute function forbid_change();
