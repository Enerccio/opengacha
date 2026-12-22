-- Money estimates and jurisdiction policies (design §13).

create table catalog_document (
    kind          text        not null,
    version       integer     not null,
    state         text        not null,
    content       text        not null,
    content_hash  text        not null,
    authored_by   text        not null,
    authored_at   timestamptz not null,
    approved_by   text,
    approved_at   timestamptz,
    published_by  text,
    published_at  timestamptz,
    primary key (kind, version),
    constraint catalog_document_kind check (kind in ('PRICE_CATALOG', 'JURISDICTION_POLICIES')),
    constraint catalog_document_version check (version >= 1),
    constraint catalog_document_state check (state in ('DRAFT', 'APPROVED', 'PUBLISHED')),
    constraint catalog_document_content check (content is json object),
    constraint catalog_document_hash_format check (content_hash ~ '^[0-9a-f]{64}$'),
    constraint catalog_document_approved check ((state = 'DRAFT') = (approved_by is null and approved_at is null)),
    constraint catalog_document_published check ((state = 'PUBLISHED') = (published_by is not null and published_at is not null)),
    constraint catalog_document_second_person check (approved_by is null or approved_by <> authored_by)
);

comment on table catalog_document is 'Definitions stored whole: price catalogs and jurisdiction policies. DRAFT is editable, APPROVED waits for publish, PUBLISHED is frozen forever; the highest published version of a kind is in force.';
comment on column catalog_document.content is 'Canonical JSON, exactly the bytes content_hash covers.';

create function catalog_document_frozen() returns trigger
    language plpgsql as
$$
begin
    if old.state = 'PUBLISHED' then
        raise exception '% v%: a published version is frozen', old.kind, old.version using errcode = 'restrict_violation';
    end if;
    if tg_op = 'UPDATE' and new.state <> 'DRAFT' and (new.content_hash <> old.content_hash or new.content <> old.content) then
        raise exception '% v%: only a draft can be edited', old.kind, old.version using errcode = 'restrict_violation';
    end if;
    return coalesce(new, old);
end
$$;

create trigger catalog_document_frozen before update or delete on catalog_document
    for each row execute function catalog_document_frozen();

alter table player add column paid_random_opt_out boolean not null default false;
comment on column player.paid_random_opt_out is 'The player switched off paying for random rewards with paid currency (§13.4).';

-- What a price was worth in money when it was paid, and whether the player was told.

alter table pull
    add column estimate_minor        bigint,
    add column estimate_currency     text,
    add column estimate_method       text,
    add column price_catalog_version integer,
    add column estimate_shown        boolean,
    add constraint pull_estimate check (num_nulls(estimate_minor, estimate_currency, estimate_method, price_catalog_version, estimate_shown) in (0, 5)
        and coalesce(estimate_minor, 0) >= 0);

alter table shop_purchase
    add column estimate_minor        bigint,
    add column estimate_currency     text,
    add column estimate_method       text,
    add column price_catalog_version integer,
    add column estimate_shown        boolean,
    add constraint shop_purchase_estimate check (num_nulls(estimate_minor, estimate_currency, estimate_method, price_catalog_version, estimate_shown) in (0, 5)
        and coalesce(estimate_minor, 0) >= 0);

comment on column pull.estimate_minor is 'The money equivalent of this pull''s cost, in minor units of estimate_currency; null if it has none. Always computed; estimate_shown says whether the player''s policy showed it.';
comment on column shop_purchase.estimate_minor is 'The money equivalent of the whole price, in minor units of estimate_currency; null if it has none. Always computed; estimate_shown says whether the player''s policy showed it.';
