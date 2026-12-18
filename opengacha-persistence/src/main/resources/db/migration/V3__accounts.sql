-- Accounts (design §11.5, §13.4, §14.2): account attributes on player, login identities and the
-- audit log of account changes. Sessions are not here: they live in Valkey (§2).

alter table player
    add column display_name     text,
    add column jurisdiction     text,
    add column store_country    text,
    add column age_status       text    not null default 'UNKNOWN',
    add column guardian_consent boolean not null default false,
    add column updated_at       timestamptz;

update player set updated_at = created_at;

alter table player
    alter column updated_at set not null,
    add constraint player_display_name_length check (char_length(display_name) between 1 and 32),
    add constraint player_jurisdiction_format check (jurisdiction ~ '^[A-Z]{2}$'),
    add constraint player_store_country_format check (store_country ~ '^[A-Z]{2}$'),
    add constraint player_age_status check (age_status in ('UNKNOWN', 'MINOR', 'ADULT'));

comment on column player.jurisdiction is 'ISO 3166-1 alpha-2 country of the player''s legal home (§14.1); not the server region.';
comment on column player.store_country is 'ISO 3166-1 alpha-2 country of the storefront the player buys in (§14.1).';
comment on column player.guardian_consent is 'Recorded guardian consent for a minor (§13.4).';

create table login_identity (
    provider   text        not null,
    subject    text        not null,
    region_id  smallint    not null references region,
    player_id  bigint      not null references player,
    created_at timestamptz not null,
    primary key (provider, subject, region_id),
    constraint login_identity_provider_format check (provider ~ '^[a-z][a-z0-9_]{0,31}$'),
    constraint login_identity_subject_length check (char_length(subject) between 1 and 255),
    constraint login_identity_player_in_region check ((player_id >> 48) = region_id)
);

comment on table login_identity is 'Append-only. Who may log in to which account: at most one account per identity and region; one person can have accounts in several regions (§14.2). Doubles as the account directory in a single-database deployment.';

create index login_identity_player_idx on login_identity (player_id);

create trigger login_identity_append_only before update or delete on login_identity
    for each row execute function forbid_change();

create table account_change (
    change_id  bigint      generated always as identity primary key,
    player_id  bigint      not null references player,
    region_id  smallint    not null references region,
    field      text        not null,
    old_value  text,
    new_value  text,
    reason     text        not null,
    changed_by text        not null,
    changed_at timestamptz not null,
    constraint account_change_player_in_region check ((player_id >> 48) = region_id)
);

comment on table account_change is 'Append-only audit log of account class, age status and jurisdiction changes (§11.5).';

create index account_change_player_idx on account_change (player_id);

create trigger account_change_append_only before update or delete on account_change
    for each row execute function forbid_change();
