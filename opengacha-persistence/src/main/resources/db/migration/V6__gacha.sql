-- The gacha service (design §5.3, §5.4, §10): what a pull costs, pity counters and pull history.

-- ---------------------------------------------------------------- catalog: pull cost

create table banner_type_pricing (
    banner_type_id text        primary key references banner_type,
    pull_counts    integer[]   not null,
    updated_at     timestamptz not null,
    constraint banner_type_pricing_counts check (cardinality(pull_counts) > 0 and 0 < all (pull_counts) and 100 >= all (pull_counts))
);

comment on table banner_type_pricing is 'How many pulls one request of a banner type may make. Replaced on import; each pull records what it paid.';

create table banner_type_cost (
    banner_type_id text    not null references banner_type_pricing,
    position       integer not null,
    currency_id    text    not null references currency,
    amount         bigint  not null,
    primary key (banner_type_id, position),
    constraint banner_type_cost_amount check (amount > 0)
);

comment on table banner_type_cost is 'Ways to pay for one pull, in order of preference: a batch pays as many pulls as it can with the first, then the next.';

-- ---------------------------------------------------------------- per player: pity

create table pity_counter (
    player_id    bigint      not null references player,
    region_id    smallint    not null references region,
    pity_pool_id text        not null references pity_pool,
    counter_key  text        not null,
    value        integer     not null,
    updated_at   timestamptz not null,
    primary key (player_id, pity_pool_id, counter_key),
    constraint pity_counter_positive check (value > 0),
    constraint pity_counter_player_in_region check ((player_id >> 48) = region_id)
);

comment on table pity_counter is 'A player''s pity counters per pity pool (§5.3). A counter at 0 has no row. Only the pull transaction changes them; pull history keeps every before and after.';

-- ---------------------------------------------------------------- per player: pull history

create table pull (
    pull_id            uuid        primary key,
    batch_id           uuid        not null,
    parent_pull_id     uuid        references pull,
    index_in_batch     integer     not null,
    player_id          bigint      not null references player,
    region_id          smallint    not null references region,
    banner_id          text        not null references banner,
    binding_id         bigint      not null references banner_rate_binding,
    roll_kind          text        not null,
    depth              integer     not null,
    rate_table_id      text        not null,
    rate_table_version integer     not null,
    rate_table_hash    text        not null,
    pity_pool_id       text        not null references pity_pool,
    item_id            text        not null references item,
    category_id        text        not null,
    rarity             smallint    not null,
    featured           boolean     not null,
    branch_path        text[]      not null,
    pity_triggered     text        not null,
    guarantees_used    text[]      not null,
    pity_before        text        not null,
    pity_after         text        not null,
    cost_currency_id   text        references currency,
    cost_amount        bigint,
    funded_paid        bigint      not null,
    funded_free        bigint      not null,
    funding            text        not null,
    acquisition_id     bigint      references acquisition,
    created_at         timestamptz not null,
    foreign key (rate_table_id, rate_table_version) references rate_table_version,
    constraint pull_kind check (roll_kind in ('MAIN', 'SECONDARY') and (roll_kind = 'MAIN') = (depth = 0)
        and (roll_kind = 'MAIN') = (parent_pull_id is null)),
    constraint pull_cost check ((cost_currency_id is null) = (cost_amount is null)
        and (roll_kind = 'MAIN') = (cost_currency_id is not null)),
    constraint pull_pity_triggered check (pity_triggered in ('NONE', 'SOFT', 'HARD')),
    constraint pull_funded check (funded_paid >= 0 and funded_free >= 0),
    constraint pull_player_in_region check ((player_id >> 48) = region_id)
);

comment on table pull is 'Append-only. One row per roll, main or secondary (§5.4): the event, its rate table version and hash, pity before and after, cost and its paid/free attribution, and the acquisition. Kept permanently.';
comment on column pull.rate_table_hash is 'Content hash of the banner''s rate table version, which also covers the tables of its secondary rolls.';
comment on column pull.pity_before is 'Counters of the pull''s pity pool before the roll, as key=value pairs sorted by key; empty if all were 0.';
comment on column pull.funding is 'What paid for this pull, by funding source, as source=amount pairs in spend order. Secondary rolls inherit their parent''s.';

create index pull_player_idx on pull (player_id, created_at desc);
create index pull_batch_idx on pull (batch_id);

create table pull_reward (
    pull_id     uuid    not null references pull,
    line_no     integer not null,
    rule_ref    text    not null,
    currency_id text    references currency,
    item_id     text    references item,
    amount      bigint  not null,
    primary key (pull_id, line_no),
    constraint pull_reward_one_thing check ((currency_id is null) <> (item_id is null)),
    constraint pull_reward_amount check (amount > 0)
);

comment on table pull_reward is 'Append-only. What a pull''s reward rules granted (§8.3), with the rule that granted it. Ledger entries carry source_ref pull:<pull_id>.';

create trigger pull_append_only before update or delete on pull for each row execute function forbid_change();
create trigger pull_reward_append_only before update or delete on pull_reward for each row execute function forbid_change();
