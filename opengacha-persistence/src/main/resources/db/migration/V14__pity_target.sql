-- The featured item a player aims at, for rate tables with a targeted distribution (§6.3).

create table pity_target (
    player_id    bigint      not null references player,
    region_id    smallint    not null references region,
    pity_pool_id text        not null references pity_pool,
    item_id      text        references item,
    updated_at   timestamptz not null,
    primary key (player_id, pity_pool_id),
    constraint pity_target_player_in_region check ((player_id >> 48) = region_id)
);

comment on table pity_target is 'One target per pity pool, as the points towards it are there too: points never count for another item than the one they were collected for.';
comment on column pity_target.item_id is 'Null once the player gave the target up.';

alter table pull add column target_item_id text references item;

comment on column pull.target_item_id is 'What the player aimed at; it decides the odds together with the pity before.';
