-- Inventory and grants (design §8.4, §11.4): versioned acquisition rules, grant source policies,
-- player inventories, the acquisition log and the grant log.

-- ---------------------------------------------------------------- catalog: acquisition rules

create table acquisition_rules_version (
    rules_id     text        not null,
    version      integer     not null,
    content_hash text        not null,
    created_at   timestamptz not null,
    created_by   text        not null,
    primary key (rules_id, version),
    constraint acquisition_rules_id_format check (rules_id ~ '^[a-z][a-z0-9_]{0,63}$'),
    constraint acquisition_rules_version_positive check (version > 0),
    constraint acquisition_rules_hash_format check (content_hash ~ '^[0-9a-f]{64}$')
);

comment on table acquisition_rules_version is 'Append-only. Acquisition rules (§8.4); a change is a new version. The highest version is in force.';

create table acquisition_rule (
    rules_id   text    not null,
    version    integer not null,
    subject    text    not null,
    max_copies integer,
    primary key (rules_id, version, subject),
    foreign key (rules_id, version) references acquisition_rules_version,
    constraint acquisition_rule_subject check (subject ~ '^(rarity:[0-9]{1,4}|item:[a-z][a-z0-9_]{0,63})$'),
    constraint acquisition_rule_max check (max_copies is null or max_copies > 0)
);

comment on table acquisition_rule is 'Append-only. One resolved rule per rarity (rarity:5) or item override (item:<id>, already merged over its rarity rule).';

create table acquisition_rule_grant (
    rules_id    text    not null,
    version     integer not null,
    subject     text    not null,
    outcome     text    not null,
    currency_id text    not null references currency,
    amount      bigint  not null,
    primary key (rules_id, version, subject, outcome, currency_id),
    foreign key (rules_id, version, subject) references acquisition_rule,
    constraint acquisition_rule_grant_outcome check (outcome in ('DUPLICATE', 'MAXED_CONVERTED')),
    constraint acquisition_rule_grant_amount check (amount > 0)
);

comment on table acquisition_rule_grant is 'Append-only. Currency a duplicate or a copy beyond max_copies grants.';

create trigger acquisition_rules_version_append_only before update or delete on acquisition_rules_version
    for each row execute function forbid_change();
create trigger acquisition_rule_append_only before update or delete on acquisition_rule
    for each row execute function forbid_change();
create trigger acquisition_rule_grant_append_only before update or delete on acquisition_rule_grant
    for each row execute function forbid_change();

-- ---------------------------------------------------------------- catalog: grant sources

create table grant_source (
    source_id     text        primary key,
    requires      text[]      not null,
    policy        text        not null,
    created_at    timestamptz not null,
    updated_at    timestamptz not null,
    deprecated_at timestamptz,
    constraint grant_source_id_format check (source_id ~ '^(event|login|promo_code|admin_grant|mail|service)(:[a-z0-9][a-z0-9_-]{0,62})?$')
);

comment on table grant_source is 'Grant sources (§11.4). Never deleted: grants refer to them. policy is the canonical form of the current policy.';

create table grant_source_rule (
    source_id      text   not null references grant_source,
    subject        text   not null,
    max_per_grant  bigint,
    max_per_day    bigint,
    approval_above bigint,
    primary key (source_id, subject),
    constraint grant_source_rule_limits check (coalesce(max_per_grant, 1) > 0 and coalesce(max_per_day, 1) > 0
        and coalesce(approval_above, 1) > 0)
);

comment on table grant_source_rule is 'What a grant source may grant (a currency ID or item:<pattern>), with its limits. Replaced when the policy changes; grant_source_change keeps the history.';

create table grant_source_change (
    change_id  bigint      generated always as identity primary key,
    source_id  text        not null references grant_source,
    policy     text        not null,
    changed_at timestamptz not null,
    changed_by text        not null
);

comment on table grant_source_change is 'Append-only. Every policy a grant source had, who set it and when.';

create trigger grant_source_no_delete before delete on grant_source for each row execute function forbid_change();
create trigger grant_source_change_append_only before update or delete on grant_source_change
    for each row execute function forbid_change();

-- ---------------------------------------------------------------- per player: inventory

create table inventory_item (
    player_id         bigint      not null references player,
    region_id         smallint    not null references region,
    item_id           text        not null references item,
    copies            integer     not null,
    first_acquired_at timestamptz not null,
    updated_at        timestamptz not null,
    primary key (player_id, item_id),
    constraint inventory_item_copies check (copies > 0),
    constraint inventory_item_player_in_region check ((player_id >> 48) = region_id)
);

comment on table inventory_item is 'Items a player owns, with copies. Only acquisition changes it.';

create table acquisition (
    acquisition_id bigint      generated always as identity primary key,
    player_id      bigint      not null references player,
    region_id      smallint    not null references region,
    item_id        text        not null references item,
    source_type    text        not null,
    source_ref     text        not null,
    outcome        text        not null,
    copies_before  integer     not null,
    copies_after   integer     not null,
    rules_id       text        not null,
    rules_version  integer     not null,
    created_at     timestamptz not null,
    foreign key (rules_id, rules_version) references acquisition_rules_version,
    constraint acquisition_outcome check (outcome in ('NEW', 'DUPLICATE', 'MAXED_CONVERTED')),
    constraint acquisition_copies check (copies_before >= 0 and copies_after >= copies_before
        and copies_after - copies_before <= 1),
    constraint acquisition_player_in_region check ((player_id >> 48) = region_id)
);

comment on table acquisition is 'Append-only. Every item received, from any source, with its outcome and the rules version used: replayable (§8.4). Currency it granted is in the ledger with source_ref acquisition:<id>.';

create index acquisition_player_idx on acquisition (player_id, acquisition_id);
create index acquisition_source_idx on acquisition (source_type, source_ref);

create trigger acquisition_append_only before update or delete on acquisition
    for each row execute function forbid_change();

-- ---------------------------------------------------------------- per player: grants

create table grant_record (
    grant_id    bigint      generated always as identity primary key,
    player_id   bigint      not null references player,
    region_id   smallint    not null references region,
    source_id   text        not null references grant_source,
    source_ref  text        not null,
    actor       text        not null,
    approved_by text,
    reason      text,
    ticket_ref  text,
    created_at  timestamptz not null,
    constraint grant_record_once unique (player_id, source_id, source_ref),
    constraint grant_record_second_person check (approved_by is null or approved_by <> actor),
    constraint grant_record_player_in_region check ((player_id >> 48) = region_id)
);

comment on table grant_record is 'Append-only. Every grant from a grant source (§11.4): idempotent per player, source and reference, with who triggered it and why. Ledger entries and acquisitions it caused carry source_ref grant:<id>.';

create index grant_record_daily_idx on grant_record (player_id, source_id, created_at);

create table grant_line (
    grant_id    bigint not null references grant_record,
    line_no     integer not null,
    currency_id text   references currency,
    item_id     text   references item,
    amount      bigint not null,
    primary key (grant_id, line_no),
    constraint grant_line_one_thing check ((currency_id is null) <> (item_id is null)),
    constraint grant_line_amount check (amount > 0)
);

comment on table grant_line is 'Append-only. What a grant contained: currency amounts and item copies.';

create trigger grant_record_append_only before update or delete on grant_record
    for each row execute function forbid_change();
create trigger grant_line_append_only before update or delete on grant_line
    for each row execute function forbid_change();
