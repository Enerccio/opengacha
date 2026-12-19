-- Exchange shops (design §8.5): versioned offers, per-player limits and purchase history.

-- ---------------------------------------------------------------- catalog: shop versions

create table shop_version (
    shop_id       text        not null,
    version       integer     not null,
    state         text        not null,
    content_hash  text        not null,
    authored_by   text        not null,
    authored_at   timestamptz not null,
    approved_by   text,
    approved_at   timestamptz,
    published_by  text,
    published_at  timestamptz,
    primary key (shop_id, version),
    constraint shop_version_id_format check (shop_id ~ '^[a-z][a-z0-9_]{0,63}$'),
    constraint shop_version_positive check (version >= 1),
    constraint shop_version_state check (state in ('DRAFT', 'APPROVED', 'PUBLISHED')),
    constraint shop_version_hash_format check (content_hash ~ '^[0-9a-f]{64}$'),
    constraint shop_version_approved check ((state = 'DRAFT') = (approved_by is null and approved_at is null)),
    constraint shop_version_published check ((state = 'PUBLISHED') = (published_by is not null and published_at is not null)),
    constraint shop_version_second_person check (approved_by is null or approved_by <> authored_by)
);

comment on table shop_version is 'Shop versions. DRAFT is editable, APPROVED waits for publish, PUBLISHED is frozen forever; the highest published version of a shop is in force.';

create table shop_offer (
    shop_id           text        not null,
    version           integer     not null,
    offer_id          text        not null,
    position          integer     not null,
    item_id           text        references item,
    item_count        integer,
    featured_banner_id text       references banner,
    featured_rarity   smallint,
    grant_currency_id text        references currency,
    grant_amount      bigint,
    price_currency_id text        not null references currency,
    price_amount      bigint      not null,
    limit_per_player  integer,
    limit_reset       text,
    available_from    timestamptz,
    available_to      timestamptz,
    while_banner_live text        references banner,
    primary key (shop_id, version, offer_id),
    foreign key (shop_id, version) references shop_version on delete cascade,
    constraint shop_offer_id_format check (offer_id ~ '^[a-z][a-z0-9_]{0,63}$'),
    constraint shop_offer_goods check (num_nonnulls(item_id, featured_banner_id, grant_currency_id) = 1),
    constraint shop_offer_item check ((item_id is null) = (item_count is null) and (item_count is null or item_count > 0)),
    constraint shop_offer_featured check (featured_banner_id is not null or featured_rarity is null),
    constraint shop_offer_grant check ((grant_currency_id is null) = (grant_amount is null) and (grant_amount is null or grant_amount > 0)),
    constraint shop_offer_price check (price_amount > 0),
    constraint shop_offer_limit check ((limit_per_player is null) = (limit_reset is null) and (limit_per_player is null or limit_per_player > 0)),
    constraint shop_offer_reset check (limit_reset in ('NEVER', 'DAILY', 'WEEKLY', 'MONTHLY')),
    constraint shop_offer_window check (available_from is null or available_to is null or available_from < available_to)
);

comment on table shop_offer is 'The offers of a shop version, exactly one kind of goods each. Only a draft''s offers can change.';
comment on column shop_offer.featured_banner_id is 'The player picks one featured item of the rate table this banner is bound to in their region when they buy.';
comment on column shop_offer.featured_rarity is 'The tier whose featured items are offered; null for the highest tier that has any.';
comment on column shop_offer.limit_reset is 'When the limit counts again, at the region''s daily reset: NEVER, DAILY, WEEKLY (Monday) or MONTHLY.';

create function shop_definition_frozen() returns trigger
    language plpgsql as
$$
declare
    current_state text;
begin
    if tg_table_name = 'shop_version' then
        if old.state = 'PUBLISHED' then
            raise exception 'shop % v%: a published version is frozen', old.shop_id, old.version
                using errcode = 'restrict_violation';
        end if;
        if tg_op = 'UPDATE' and new.state <> 'DRAFT' and new.content_hash <> old.content_hash then
            raise exception 'shop % v%: only a draft can be edited', old.shop_id, old.version
                using errcode = 'restrict_violation';
        end if;
        return coalesce(new, old);
    end if;
    select state into current_state from shop_version
        where shop_id = coalesce(new.shop_id, old.shop_id) and version = coalesce(new.version, old.version);
    if current_state is not null and current_state <> 'DRAFT' then
        raise exception 'shop % v%: offers can only change in a draft', coalesce(new.shop_id, old.shop_id),
            coalesce(new.version, old.version) using errcode = 'restrict_violation';
    end if;
    return coalesce(new, old);
end
$$;

create trigger shop_version_frozen before update or delete on shop_version
    for each row execute function shop_definition_frozen();
create trigger shop_offer_frozen before insert or update or delete on shop_offer
    for each row execute function shop_definition_frozen();

-- ---------------------------------------------------------------- per player: limits and purchases

create table shop_limit (
    player_id   bigint      not null references player,
    region_id   smallint    not null references region,
    shop_id     text        not null,
    offer_id    text        not null,
    period      text        not null,
    count       integer     not null,
    updated_at  timestamptz not null,
    primary key (player_id, shop_id, offer_id, period),
    constraint shop_limit_count check (count > 0),
    constraint shop_limit_player_in_region check ((player_id >> 48) = region_id)
);

comment on table shop_limit is 'How many times a player bought an offer in a limit period. Counted per shop and offer across versions, so a new price does not reset a limit.';
comment on column shop_limit.period is '"all" for limits that never reset; otherwise the region-local day (2027-01-15), ISO week (2027-W03) or month (2027-01) after the daily reset.';

create table shop_purchase (
    purchase_id       uuid        primary key,
    player_id         bigint      not null references player,
    region_id         smallint    not null references region,
    shop_id           text        not null,
    shop_version      integer     not null,
    offer_id          text        not null,
    period            text        not null,
    quantity          integer     not null,
    item_id           text        references item,
    item_count        integer,
    grant_currency_id text        references currency,
    grant_amount      bigint,
    price_currency_id text        not null references currency,
    price_amount      bigint      not null,
    funded_paid       bigint      not null,
    funded_free       bigint      not null,
    created_at        timestamptz not null,
    foreign key (shop_id, shop_version, offer_id) references shop_offer (shop_id, version, offer_id),
    constraint shop_purchase_quantity check (quantity > 0),
    constraint shop_purchase_goods check (num_nonnulls(item_id, grant_currency_id) = 1),
    constraint shop_purchase_price check (price_amount > 0 and funded_paid >= 0 and funded_free >= 0
        and funded_paid + funded_free = price_amount),
    constraint shop_purchase_player_in_region check ((player_id >> 48) = region_id)
);

comment on table shop_purchase is 'One purchase: what it gave and what it cost in total. Its ledger entries and acquisitions carry source_ref shop:<purchase_id>. Append-only.';

create index shop_purchase_player_idx on shop_purchase (player_id, created_at desc);

create trigger shop_purchase_append_only before update or delete on shop_purchase for each row execute function forbid_change();
