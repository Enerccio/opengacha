-- Wallet (design §5.1, §5.2, §8.1): currency definitions, the append-only ledger, cached
-- balances, currency lots with their consumption, and ended currency scopes.
--
-- Invariant, checked by reconciliation: for every player and currency
--   sum(currency_lot.remaining) = balance.amount = sum(ledger.delta)

create table currency (
    currency_id        text        primary key,
    kind               text        not null,
    scope_type         text        not null,
    scope_ref          text,
    cap                bigint,
    overflow_action    text,
    overflow_to        text        references currency deferrable initially deferred,
    overflow_from      integer,
    overflow_to_units  integer,
    scope_end_action   text,
    scope_end_to       text        references currency deferrable initially deferred,
    scope_end_from     integer,
    scope_end_to_units integer,
    spend_order        text[]      not null,
    created_at         timestamptz not null,
    updated_at         timestamptz not null,
    deprecated_at      timestamptz,
    constraint currency_id_format check (currency_id ~ '^[a-z][a-z0-9_]{0,63}$'),
    constraint currency_kind check (kind in ('PREMIUM', 'STANDARD', 'TOKEN')),
    constraint currency_scope check (scope_type in ('GLOBAL', 'TAG', 'POOL', 'BANNER')
        and (scope_type = 'GLOBAL') = (scope_ref is null)),
    constraint currency_cap check (cap is null or cap > 0),
    constraint currency_overflow check ((cap is null) = (overflow_action is null)
        and (overflow_action is null or overflow_action in ('CONVERT', 'DISCARD'))
        and (overflow_action = 'CONVERT') = (overflow_to is not null and overflow_from > 0 and overflow_to_units > 0)),
    constraint currency_scope_end check ((scope_type = 'GLOBAL') = (scope_end_action is null)
        and (scope_end_action is null or scope_end_action in ('CONVERT', 'EXPIRE', 'KEEP'))
        and (scope_end_action = 'CONVERT') = (scope_end_to is not null and scope_end_from > 0 and scope_end_to_units > 0)),
    constraint currency_premium_unscoped check (kind <> 'PREMIUM' or (scope_type = 'GLOBAL' and cap is null))
);

comment on table currency is 'Currency definitions (§8.1). Never deleted. Kind and scope are fixed once created; caps and policies can change.';

create function currency_identity_fixed() returns trigger language plpgsql as $$
begin
    if new.kind <> old.kind or new.scope_type <> old.scope_type or new.scope_ref is distinct from old.scope_ref then
        raise exception 'currency %: kind and scope cannot change', old.currency_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger currency_identity_fixed before update on currency for each row execute function currency_identity_fixed();
create trigger currency_no_delete before delete on currency for each row execute function forbid_change();

create table currency_scope_end (
    currency_id text        not null references currency,
    region_id   smallint    not null references region,
    ended_at    timestamptz not null,
    reason      text        not null,
    ended_by    text        not null,
    primary key (currency_id, region_id)
);

comment on table currency_scope_end is 'Append-only. When a scoped currency''s scope ended in a region; its balances are then converted, expired or kept, and grants fail.';

create trigger currency_scope_end_append_only before update or delete on currency_scope_end
    for each row execute function forbid_change();

-- ---------------------------------------------------------------- per player

create table balance (
    player_id   bigint      not null references player,
    region_id   smallint    not null references region,
    currency_id text        not null references currency,
    amount      bigint      not null,
    updated_at  timestamptz not null,
    primary key (player_id, currency_id),
    constraint balance_not_negative check (amount >= 0),
    constraint balance_player_in_region check ((player_id >> 48) = region_id)
);

comment on table balance is 'Cached balances: a projection of the ledger that can always be rebuilt from it.';

create table currency_lot (
    lot_id              bigint      generated always as identity primary key,
    txn_id              uuid        not null,
    player_id           bigint      not null references player,
    region_id           smallint    not null references region,
    currency_id         text        not null references currency,
    kind                text        not null,
    grant_class         text        not null,
    source_type         text        not null,
    source_ref          text        not null,
    platform            text        not null,
    unit_value_minor    bigint,
    unit_value_currency text,
    granted_at          timestamptz not null,
    expires_at          timestamptz,
    original            bigint      not null,
    remaining           bigint      not null,
    constraint currency_lot_kind check (kind in ('PAID', 'FREE')),
    constraint currency_lot_grant_class check (grant_class in ('PLAYER', 'INTERNAL')),
    constraint currency_lot_platform check (platform in ('APPLE', 'GOOGLE', 'WEB', 'NONE')),
    constraint currency_lot_amounts check (original > 0 and remaining between 0 and original),
    constraint currency_lot_unit_value check ((unit_value_minor is null) = (unit_value_currency is null)),
    constraint currency_lot_player_in_region check ((player_id >> 48) = region_id)
);

comment on table currency_lot is 'Where currency came from (§5.2). Only remaining changes, and only downwards: spent, expired or converted.';

create index currency_lot_open_idx on currency_lot (player_id, currency_id) where remaining > 0;
create index currency_lot_expiry_idx on currency_lot (expires_at) where remaining > 0 and expires_at is not null;

create function currency_lot_only_drains() returns trigger language plpgsql as $$
begin
    if row(new.lot_id, new.txn_id, new.player_id, new.region_id, new.currency_id, new.kind, new.grant_class,
           new.source_type, new.source_ref, new.platform, new.unit_value_minor, new.unit_value_currency,
           new.granted_at, new.expires_at, new.original)
       is distinct from
       row(old.lot_id, old.txn_id, old.player_id, old.region_id, old.currency_id, old.kind, old.grant_class,
           old.source_type, old.source_ref, old.platform, old.unit_value_minor, old.unit_value_currency,
           old.granted_at, old.expires_at, old.original) then
        raise exception 'currency lot %: only remaining can change', old.lot_id using errcode = 'restrict_violation';
    end if;
    if new.remaining > old.remaining then
        raise exception 'currency lot %: remaining can only go down', old.lot_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger currency_lot_only_drains before update on currency_lot for each row execute function currency_lot_only_drains();
create trigger currency_lot_no_delete before delete on currency_lot for each row execute function forbid_change();

create table ledger (
    entry_id        bigint      generated always as identity primary key,
    txn_id          uuid        not null,
    player_id       bigint      not null references player,
    region_id       smallint    not null references region,
    currency_id     text        not null references currency,
    delta           bigint      not null,
    balance_after   bigint      not null,
    reason          text        not null,
    source_type     text        not null,
    source_ref      text        not null,
    overflow_amount bigint,
    overflow_action text,
    created_at      timestamptz not null,
    constraint ledger_balance_not_negative check (balance_after >= 0),
    constraint ledger_reason check (reason in ('GRANT', 'SPEND', 'EXPIRY', 'SCOPE_END', 'CONVERSION')),
    constraint ledger_overflow check ((overflow_amount is null) = (overflow_action is null)
        and (overflow_amount is null or overflow_amount > 0)),
    constraint ledger_player_in_region check ((player_id >> 48) = region_id)
);

comment on table ledger is 'Append-only record of every currency change (§5.1). An overflow is recorded on the grant it cut: nothing is lost silently.';
comment on column ledger.overflow_amount is 'Part of the grant above the cap; converted (see the CONVERSION entry of the same txn) or discarded.';

create index ledger_player_idx on ledger (player_id, currency_id, entry_id);
create index ledger_txn_idx on ledger (txn_id);

-- A grant is idempotent per source: the same source type and reference grant a currency once.
create unique index ledger_grant_once_idx on ledger (player_id, currency_id, source_type, source_ref) where reason = 'GRANT';

create trigger ledger_append_only before update or delete on ledger for each row execute function forbid_change();

create table lot_consumption (
    txn_id uuid   not null,
    lot_id bigint not null references currency_lot,
    amount bigint not null,
    primary key (txn_id, lot_id),
    constraint lot_consumption_positive check (amount > 0)
);

comment on table lot_consumption is 'Append-only. Which lots a spend, expiry or conversion drew from: whose money paid for what.';

create trigger lot_consumption_append_only before update or delete on lot_consumption
    for each row execute function forbid_change();
