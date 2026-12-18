-- Catalog: categories, items, pity pools, banner types, versioned rate tables, banners, their
-- per-region state and rate bindings (design §7, §9, §14.4).
--
-- Published data is frozen in the database itself, not only by the application: triggers reject
-- changes to published rate table versions and published banner definitions, and append-only
-- tables reject every UPDATE and DELETE, even from the schema owner.

create function forbid_change() returns trigger language plpgsql as $$
begin
    raise exception '% is append-only: % is not allowed', tg_table_name, tg_op
        using errcode = 'restrict_violation';
end
$$;

-- ---------------------------------------------------------------- categories and items

create table category (
    category_id   text        primary key,
    acquisition   text,
    created_at    timestamptz not null,
    updated_at    timestamptz not null,
    deprecated_at timestamptz,
    constraint category_id_format check (category_id ~ '^[a-z][a-z0-9_]{0,63}$')
);

comment on table category is 'Item categories. Never deleted: pull history and inventories refer to them; no longer configured means deprecated.';
comment on column category.acquisition is 'ID of the acquisition rules (new / duplicate / maxed), §8.4.';

create table item (
    item_id       text        primary key,
    category_id   text        not null references category,
    rarity        smallint    not null,
    tags          text[]      not null,
    created_at    timestamptz not null,
    updated_at    timestamptz not null,
    deprecated_at timestamptz,
    constraint item_id_format check (item_id ~ '^[a-z][a-z0-9_]{0,63}$'),
    constraint item_rarity_range check (rarity between 0 and 1000)
);

comment on table item is 'Items and units. Never deleted. Category and rarity are fixed once created; tags can change.';

create index item_category_idx on item (category_id);

create function item_identity_fixed() returns trigger language plpgsql as $$
begin
    if new.category_id <> old.category_id or new.rarity <> old.rarity then
        raise exception 'item %: category and rarity cannot change', old.item_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger item_identity_fixed before update on item for each row execute function item_identity_fixed();
create trigger item_no_delete before delete on item for each row execute function forbid_change();
create trigger category_no_delete before delete on category for each row execute function forbid_change();

-- ---------------------------------------------------------------- pity pools and banner types

create table pity_pool (
    pity_pool_id text        primary key,
    tags         text[]      not null,
    counters     text[]      not null,
    created_at   timestamptz not null,
    updated_at   timestamptz not null,
    constraint pity_pool_id_format check (pity_pool_id ~ '^[a-z][a-z0-9_]{0,63}$')
);

comment on table pity_pool is 'Sets of pity counters shared by every banner whose type points at them. Tags and counters can only be added: removing one would silently drop players'' progress.';

create function pity_pool_grow_only() returns trigger language plpgsql as $$
begin
    if not (new.tags @> old.tags and new.counters @> old.counters) then
        raise exception 'pity pool %: tags and counters can only be added', old.pity_pool_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger pity_pool_grow_only before update on pity_pool for each row execute function pity_pool_grow_only();
create trigger pity_pool_no_delete before delete on pity_pool for each row execute function forbid_change();

create table banner_type (
    banner_type_id text        primary key,
    pity_pool_id   text        not null references pity_pool,
    tags           text[]      not null,
    created_at     timestamptz not null,
    constraint banner_type_id_format check (banner_type_id ~ '^[a-z][a-z0-9_]{0,63}$')
);

comment on table banner_type is 'Append-only. A banner type fixes the pity pool its banners share; pointing a type at another pool would move players'' pity, so it takes a new type.';

create trigger banner_type_append_only before update or delete on banner_type for each row execute function forbid_change();

-- ---------------------------------------------------------------- rate table versions

create table rate_table_version (
    rate_table_id      text        not null,
    version            integer     not null,
    pity_pool_id       text        not null references pity_pool,
    state              text        not null,
    content_hash       text        not null,
    snapshot           text        not null,
    authored_by        text        not null,
    authored_at        timestamptz not null,
    approved_by        text,
    approved_at        timestamptz,
    published_by       text,
    published_at       timestamptz,
    pity_diff          text,
    confirmation       text,
    primary key (rate_table_id, version),
    constraint rate_table_version_id_format check (rate_table_id ~ '^[a-z][a-z0-9_]{0,63}$'),
    constraint rate_table_version_positive check (version >= 1),
    constraint rate_table_version_state check (state in ('DRAFT', 'APPROVED', 'PUBLISHED')),
    constraint rate_table_version_hash_format check (content_hash ~ '^[0-9a-f]{64}$'),
    constraint rate_table_version_approved check ((state = 'DRAFT') = (approved_by is null and approved_at is null)),
    constraint rate_table_version_published check ((state = 'PUBLISHED') = (published_by is not null and published_at is not null)),
    constraint rate_table_version_second_person check (approved_by is null or approved_by <> authored_by)
);

comment on table rate_table_version is 'Rate table versions. DRAFT is editable, APPROVED waits for publish, PUBLISHED is frozen forever (§9.1).';
comment on column rate_table_version.snapshot is 'Self-contained YAML: the table, its reward rules, secondary tables, items and pools. Loading it must give content_hash.';
comment on column rate_table_version.pity_diff is 'Changes against the previously published version, as shown when publishing.';
comment on column rate_table_version.confirmation is 'Why unfavourable changes in pity_diff were accepted.';

create function rate_table_version_frozen() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        if old.state <> 'DRAFT' then
            raise exception 'rate table % v%: only drafts can be deleted', old.rate_table_id, old.version
                using errcode = 'restrict_violation';
        end if;
        return old;
    end if;
    if old.state = 'PUBLISHED' then
        raise exception 'rate table % v% is published and cannot change', old.rate_table_id, old.version
            using errcode = 'restrict_violation';
    end if;
    if new.rate_table_id <> old.rate_table_id or new.version <> old.version then
        raise exception 'rate table % v%: the ID and version cannot change', old.rate_table_id, old.version
            using errcode = 'restrict_violation';
    end if;
    if new.state = 'PUBLISHED' and old.state <> 'APPROVED' then
        raise exception 'rate table % v%: only an approved version can be published', old.rate_table_id, old.version
            using errcode = 'restrict_violation';
    end if;
    if new.state <> 'DRAFT' and (new.snapshot <> old.snapshot or new.content_hash <> old.content_hash) then
        raise exception 'rate table % v%: only a draft can be edited', old.rate_table_id, old.version
            using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger rate_table_version_frozen before update or delete on rate_table_version
    for each row execute function rate_table_version_frozen();

-- ---------------------------------------------------------------- banners

create table banner (
    banner_id          text        primary key,
    banner_type_id     text        not null references banner_type,
    tags               text[]      not null,
    rate_table_id      text        not null,
    rate_table_version integer     not null,
    start_at           timestamptz,
    start_local        timestamp,
    end_at             timestamptz,
    end_local          timestamp,
    state              text        not null,
    authored_by        text        not null,
    authored_at        timestamptz not null,
    approved_by        text,
    approved_at        timestamptz,
    published_by       text,
    published_at       timestamptz,
    constraint banner_id_format check (banner_id ~ '^[a-z][a-z0-9_]{0,63}$'),
    constraint banner_start_one check ((start_at is null) <> (start_local is null)),
    constraint banner_end_one check ((end_at is null) <> (end_local is null)),
    constraint banner_state check (state in ('DRAFT', 'APPROVED', 'PUBLISHED')),
    constraint banner_approved check ((state = 'DRAFT') = (approved_by is null and approved_at is null)),
    constraint banner_published check ((state = 'PUBLISHED') = (published_by is not null and published_at is not null)),
    constraint banner_second_person check (approved_by is null or approved_by <> authored_by)
);

comment on table banner is 'Banner definitions: the global base of §14.4. Frozen once published; after that only banner_region and banner_rate_binding change.';
comment on column banner.start_local is 'Wall-clock time, resolved in each region''s timezone at publish.';

create table banner_overlay (
    banner_id          text      not null references banner,
    region_code        text      not null,
    enabled            boolean,
    start_at           timestamptz,
    start_local        timestamp,
    end_at             timestamptz,
    end_local          timestamp,
    rate_table_id      text,
    rate_table_version integer,
    primary key (banner_id, region_code),
    constraint banner_overlay_start_one check (start_at is null or start_local is null),
    constraint banner_overlay_end_one check (end_at is null or end_local is null),
    constraint banner_overlay_table check ((rate_table_id is null) = (rate_table_version is null))
);

comment on table banner_overlay is 'What one region changes in a banner definition; null keeps the base.';

create function banner_definition_frozen() returns trigger language plpgsql as $$
declare
    current_state text;
begin
    if tg_table_name = 'banner' then
        if tg_op = 'DELETE' then
            raise exception 'banners cannot be deleted' using errcode = 'restrict_violation';
        end if;
        if old.state = 'PUBLISHED' then
            raise exception 'banner % is published and cannot change', old.banner_id using errcode = 'restrict_violation';
        end if;
        if new.banner_id <> old.banner_id then
            raise exception 'banner %: the ID cannot change', old.banner_id using errcode = 'restrict_violation';
        end if;
        if new.state = 'PUBLISHED' and old.state <> 'APPROVED' then
            raise exception 'banner %: only an approved banner can be published', old.banner_id
                using errcode = 'restrict_violation';
        end if;
        if new.state <> 'DRAFT' and row(new.banner_type_id, new.tags, new.rate_table_id, new.rate_table_version,
                new.start_at, new.start_local, new.end_at, new.end_local)
                is distinct from row(old.banner_type_id, old.tags, old.rate_table_id, old.rate_table_version,
                old.start_at, old.start_local, old.end_at, old.end_local) then
            raise exception 'banner %: only a draft can be edited', old.banner_id using errcode = 'restrict_violation';
        end if;
        return new;
    end if;
    select state into current_state from banner where banner_id = coalesce(new.banner_id, old.banner_id);
    if current_state <> 'DRAFT' then
        raise exception 'banner %: overlays can only change in a draft', coalesce(new.banner_id, old.banner_id)
            using errcode = 'restrict_violation';
    end if;
    return coalesce(new, old);
end
$$;

create trigger banner_definition_frozen before update or delete on banner
    for each row execute function banner_definition_frozen();
create trigger banner_overlay_frozen before insert or update or delete on banner_overlay
    for each row execute function banner_definition_frozen();

-- ---------------------------------------------------------------- published banners per region

create table banner_region (
    banner_id    text        not null references banner,
    region_id    smallint    not null references region,
    enabled      boolean     not null,
    starts_at    timestamptz not null,
    ends_at      timestamptz not null,
    paused       boolean     not null,
    pause_reason text,
    updated_at   timestamptz not null,
    updated_by   text        not null,
    primary key (banner_id, region_id),
    constraint banner_region_schedule check (starts_at < ends_at),
    constraint banner_region_pause_reason check (not paused or pause_reason is not null)
);

comment on table banner_region is 'A published banner as one region sees it: the effective schedule, availability and the kill switch (§9.4). Every change is logged in banner_region_change.';

create table banner_region_change (
    change_id  bigint      generated always as identity primary key,
    banner_id  text        not null references banner,
    region_id  smallint    not null references region,
    change     text        not null,
    reason     text        not null,
    changed_by text        not null,
    changed_at timestamptz not null
);

comment on table banner_region_change is 'Append-only log of schedule changes, pauses and resumes of published banners.';

create index banner_region_change_banner_idx on banner_region_change (banner_id, region_id);

create trigger banner_region_change_append_only before update or delete on banner_region_change
    for each row execute function forbid_change();

create table banner_rate_binding (
    binding_id          bigint      generated always as identity primary key,
    banner_id           text        not null references banner,
    region_id           smallint    not null references region,
    rate_table_id       text        not null,
    rate_table_version  integer     not null,
    effective_from      timestamptz not null,
    reason              text        not null,
    requested_by        text        not null,
    approved_by         text        not null,
    created_at          timestamptz not null,
    pity_diff           text,
    confirmation        text,
    disclosure_json     text        not null,
    disclosure_markdown text        not null,
    foreign key (rate_table_id, rate_table_version) references rate_table_version,
    constraint banner_rate_binding_second_person check (approved_by <> requested_by)
);

comment on table banner_rate_binding is 'Append-only (§9.2). The active binding of a banner in a region is the latest with effective_from <= now; a revert is a new binding. Each row keeps the disclosure players were shown while it was active.';

create index banner_rate_binding_active_idx on banner_rate_binding (banner_id, region_id, effective_from desc, binding_id desc);

create function banner_rate_binding_published() returns trigger language plpgsql as $$
begin
    if not exists (select 1 from rate_table_version
                   where rate_table_id = new.rate_table_id and version = new.rate_table_version and state = 'PUBLISHED') then
        raise exception 'rate table % v% is not published', new.rate_table_id, new.rate_table_version
            using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger banner_rate_binding_published before insert on banner_rate_binding
    for each row execute function banner_rate_binding_published();
create trigger banner_rate_binding_append_only before update or delete on banner_rate_binding
    for each row execute function forbid_change();
