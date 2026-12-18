-- Baseline schema: regions, players and the idempotency store.
--
-- Conventions (see the module README):
--   * every player-scoped table carries region_id and player_id
--   * timestamps are timestamptz and are supplied by the application clock, never by now()
--   * amounts are bigint; probabilities are integer ppm
--   * append-only tables get no UPDATE/DELETE grant for the application role (R__grants.sql)

create table region (
    region_id   smallint    primary key,
    code        text        not null unique,
    timezone    text        not null,
    daily_reset time        not null,
    created_at  timestamptz not null,
    constraint region_id_range check (region_id between 1 and 32767),
    constraint region_code_format check (code ~ '^[a-z][a-z0-9_]{0,31}$')
);

comment on table region is 'Server regions. Each region has its own economy; an account belongs to exactly one.';
comment on column region.daily_reset is 'Local time of the daily reset, in the region''s timezone.';

create table player (
    player_id     bigint      primary key,
    region_id     smallint    not null references region,
    account_class text        not null,
    created_at    timestamptz not null,
    constraint player_id_embeds_region check ((player_id >> 48) = region_id),
    constraint player_id_has_local_number check ((player_id & 281474976710655) > 0),
    constraint player_account_class check (account_class in ('PLAYER', 'TESTER', 'STREAMER', 'STAFF'))
);

comment on table player is 'Player accounts. Every player transaction starts by locking this row (SELECT ... FOR UPDATE).';
comment on column player.player_id is 'Top 15 bits: region_id. Low 48 bits: region-local number.';

create index player_region_idx on player (region_id);

create table idempotency (
    player_id       bigint      not null references player,
    region_id       smallint    not null references region,
    idempotency_key text        not null,
    request_hash    text        not null,
    response        text        not null,
    created_at      timestamptz not null,
    primary key (player_id, idempotency_key),
    constraint idempotency_key_length check (char_length(idempotency_key) between 1 and 128),
    constraint idempotency_request_hash_format check (request_hash ~ '^[0-9a-f]{64}$')
);

comment on table idempotency is 'Append-only. Stored responses of idempotent requests, written in the same transaction as the work.';
comment on column idempotency.request_hash is 'SHA-256 (hex) of the canonical request, to reject a key reused for a different request.';
