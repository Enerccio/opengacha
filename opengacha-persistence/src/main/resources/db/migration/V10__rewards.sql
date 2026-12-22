-- Mail, promo codes and drops (design §11).

alter table catalog_document drop constraint catalog_document_kind;
alter table catalog_document add constraint catalog_document_kind check (kind in ('PRICE_CATALOG', 'JURISDICTION_POLICIES', 'DROP_TYPES'));

-- ---------------------------------------------------------------- campaigns

create table campaign (
    kind          text        not null,
    campaign_id   text        not null,
    state         text        not null,
    content       text        not null,
    content_hash  text        not null,
    shared_code   text,
    ends_at       timestamptz not null,
    authored_by   text        not null,
    authored_at   timestamptz not null,
    approved_by   text,
    approved_at   timestamptz,
    published_by  text,
    published_at  timestamptz,
    cancelled_by  text,
    cancelled_at  timestamptz,
    cancel_reason text,
    primary key (kind, campaign_id),
    constraint campaign_kind check (kind in ('MAIL', 'PROMO_CODE')),
    constraint campaign_id_format check (campaign_id ~ '^[a-z][a-z0-9_-]{0,63}$'),
    constraint campaign_state check (state in ('DRAFT', 'APPROVED', 'PUBLISHED', 'CANCELLED')),
    constraint campaign_content check (content is json object),
    constraint campaign_hash_format check (content_hash ~ '^[0-9a-f]{64}$'),
    constraint campaign_code check (shared_code is null or kind = 'PROMO_CODE' and shared_code ~ '^[A-Z0-9]{4,32}$'),
    constraint campaign_approved check ((state = 'DRAFT') = (approved_by is null and approved_at is null)),
    constraint campaign_published check ((state in ('PUBLISHED', 'CANCELLED')) = (published_by is not null and published_at is not null)),
    constraint campaign_cancelled check ((state = 'CANCELLED') = (cancelled_by is not null and cancelled_at is not null and cancel_reason is not null)),
    constraint campaign_second_person check (approved_by is null or approved_by <> authored_by)
);

comment on table campaign is 'Mail campaigns and promo campaigns (§11.7, §11.9). Stored once, however many players may claim. DRAFT is editable; a PUBLISHED one never changes, except to CANCELLED.';
comment on column campaign.shared_code is 'The code all players enter, normalized; null for mail and for campaigns with single-use codes.';

create unique index campaign_code_idx on campaign (shared_code) where state = 'PUBLISHED';
create index campaign_live_idx on campaign (kind, ends_at) where state = 'PUBLISHED';

create function campaign_frozen() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' then
        raise exception 'campaign %: campaigns are never deleted', old.campaign_id using errcode = 'restrict_violation';
    end if;
    if old.state = 'CANCELLED' or old.state = 'PUBLISHED' and new.state <> 'CANCELLED' then
        raise exception 'campaign %: a published campaign can only be cancelled', old.campaign_id using errcode = 'restrict_violation';
    end if;
    if new.state <> 'DRAFT' and (new.content <> old.content or new.content_hash <> old.content_hash
            or new.shared_code is distinct from old.shared_code or new.ends_at <> old.ends_at) then
        raise exception 'campaign %: only a draft can be edited', old.campaign_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger campaign_frozen before update or delete on campaign for each row execute function campaign_frozen();

-- ---------------------------------------------------------------- mail

create table mail_claim (
    campaign_id text        not null,
    player_id   bigint      not null references player,
    region_id   smallint    not null references region,
    kind        text        not null default 'MAIL',
    grant_id    bigint      references grant_record,
    claimed_at  timestamptz not null,
    primary key (campaign_id, player_id),
    foreign key (kind, campaign_id) references campaign,
    constraint mail_claim_kind check (kind = 'MAIL'),
    constraint mail_claim_player_in_region check ((player_id >> 48) = region_id)
);

comment on table mail_claim is 'Append-only. Who claimed a mail campaign; written only when a player claims. grant_id is null if it had no attachments.';

create index mail_claim_player_idx on mail_claim (player_id);

create table mail (
    mail_id     uuid        primary key,
    player_id   bigint      not null references player,
    region_id   smallint    not null references region,
    source_id   text        not null,
    source_ref  text        not null,
    title       text        not null,
    body        text        not null,
    attachments text        not null,
    actor       text        not null,
    approved_by text,
    reason      text,
    ticket_ref  text,
    created_at  timestamptz not null,
    expires_at  timestamptz,
    claimed_at  timestamptz,
    grant_id    bigint      references grant_record,
    constraint mail_once unique (player_id, source_id, source_ref),
    constraint mail_attachments check (attachments is json array),
    constraint mail_second_person check (approved_by is null or approved_by <> actor),
    constraint mail_granted check (grant_id is null or claimed_at is not null),
    constraint mail_player_in_region check ((player_id >> 48) = region_id)
);

comment on table mail is 'Mail to one player: from support, a game service, an abandoned drop, or a notice (source_id notice). Attachments are granted when claimed, never before.';

create function mail_once_claimed() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' or old.claimed_at is not null
            or (to_jsonb(new) - 'claimed_at' - 'grant_id') <> (to_jsonb(old) - 'claimed_at' - 'grant_id') then
        raise exception 'mail %: a mail can only be claimed, once', old.mail_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger mail_once_claimed before update or delete on mail for each row execute function mail_once_claimed();

create trigger mail_claim_append_only before update or delete on mail_claim for each row execute function forbid_change();

-- ---------------------------------------------------------------- promo codes

create table promo_batch (
    batch_id    uuid        primary key,
    campaign_id text        not null,
    kind        text        not null default 'PROMO_CODE',
    codes       integer     not null,
    created_by  text        not null,
    created_at  timestamptz not null,
    foreign key (kind, campaign_id) references campaign,
    constraint promo_batch_kind check (kind = 'PROMO_CODE'),
    constraint promo_batch_codes check (codes > 0)
);

comment on table promo_batch is 'Append-only. Every batch of single-use codes: who generated how many, when.';

create index promo_batch_campaign_idx on promo_batch (campaign_id);

create table promo_code (
    code_hash   text        primary key,
    campaign_id text        not null,
    batch_id    uuid        not null references promo_batch,
    player_id   bigint      references player,
    redeemed_at timestamptz,
    constraint promo_code_hash_format check (code_hash ~ '^[0-9a-f]{64}$'),
    constraint promo_code_redeemed check ((player_id is null) = (redeemed_at is null))
);

comment on table promo_code is 'Single-use codes, as HMAC-SHA-256 with a server key; the codes themselves are shown once, when generated.';

create table promo_counter (
    campaign_id text   primary key,
    redeemed    bigint not null,
    constraint promo_counter_positive check (redeemed > 0)
);

comment on table promo_counter is 'Redemptions so far, kept only for campaigns with a total limit: its row lock makes the limit exact.';

create table promo_redemption (
    redemption_id bigint      generated always as identity primary key,
    campaign_id   text        not null,
    kind          text        not null default 'PROMO_CODE',
    player_id     bigint      not null references player,
    region_id     smallint    not null references region,
    code_hash     text        references promo_code,
    redeemed_at   timestamptz not null,
    foreign key (kind, campaign_id) references campaign,
    constraint promo_redemption_kind check (kind = 'PROMO_CODE'),
    constraint promo_redemption_player_in_region check ((player_id >> 48) = region_id)
);

comment on table promo_redemption is 'Append-only. Every redemption. What it granted is in grant_record with source_ref promo:<campaign>:<redemption_id>; code_hash is null for a shared code.';

create index promo_redemption_player_idx on promo_redemption (campaign_id, player_id);

create trigger promo_batch_append_only before update or delete on promo_batch for each row execute function forbid_change();
create trigger promo_redemption_append_only before update or delete on promo_redemption for each row execute function forbid_change();

-- ---------------------------------------------------------------- drops

create table reward_drop (
    drop_id       uuid        primary key,
    player_id     bigint      not null references player,
    region_id     smallint    not null references region,
    source_id     text        not null references grant_source,
    source_ref    text        not null,
    type_id       text        not null,
    types_version integer     not null,
    contents      text        not null,
    state         text        not null,
    on_abandon    text        not null,
    opened_at     timestamptz not null,
    abandon_at    timestamptz,
    closed_at     timestamptz,
    closed_by     text,
    grant_id      bigint      references grant_record,
    mail_id       uuid        references mail,
    constraint reward_drop_once unique (player_id, source_id, source_ref),
    constraint reward_drop_contents check (contents is json array),
    constraint reward_drop_state check (state in ('OPEN', 'CLAIMED', 'MAILED', 'EXPIRED')),
    constraint reward_drop_policy check (on_abandon in ('AUTO_COLLECT', 'MAIL', 'PERSIST', 'EXPIRE')),
    constraint reward_drop_closed check ((state = 'OPEN') = (closed_at is null) and (closed_at is null) = (closed_by is null)),
    constraint reward_drop_delivered check ((state = 'CLAIMED') = (grant_id is not null) and (state = 'MAILED') = (mail_id is not null)),
    constraint reward_drop_player_in_region check ((player_id >> 48) = region_id)
);

comment on table reward_drop is 'Opened chests and world drops (§11.1, §11.2). The contents are rolled and stored when it opens; the player owns them from then on. Leaving the world never deletes a row, it closes it according to on_abandon.';

create index reward_drop_open_idx on reward_drop (player_id) where state = 'OPEN';
create index reward_drop_due_idx on reward_drop (abandon_at) where state = 'OPEN' and abandon_at is not null;

create function reward_drop_final() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' or old.state <> 'OPEN' or new.contents <> old.contents then
        raise exception 'drop %: a closed drop is final, and contents never change', old.drop_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger reward_drop_final before update or delete on reward_drop for each row execute function reward_drop_final();
