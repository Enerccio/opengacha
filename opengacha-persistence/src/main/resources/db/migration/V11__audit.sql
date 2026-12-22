-- Events for the outside (transactional outbox, §14) and proposals that wait for a second admin (§11.4, §11.6).

create table event (
    event_id    bigint      generated always as identity primary key,
    position    bigint,
    type        text        not null,
    player_id   bigint      references player,
    region_id   smallint    references region,
    actor       text,
    audit       boolean     not null,
    ref         text,
    data        text        not null,
    occurred_at timestamptz not null,
    constraint event_type check (type ~ '^[a-z][a-z0-9_]{0,62}$'),
    constraint event_data check (data is json object),
    constraint event_audit_actor check (not audit or actor is not null),
    constraint event_player_in_region check (player_id is null or (player_id >> 48) = region_id)
);

comment on table event is 'What happened, written in the transaction that did it. Delivered to the event sinks in order of position, then deleted after a while, except audit events, which are kept.';
comment on column event.position is 'Delivery order, given once the transaction has committed, so no event can appear behind one already delivered.';
comment on column event.audit is 'Whether it is a change by an operator, to the configuration or to an account.';
comment on column event.data is 'Details as JSON. No names or other personal data.';

create unique index event_position_idx on event (position);
create index event_unsequenced_idx on event (event_id) where position is null;
create index event_player_idx on event (player_id, event_id desc);
create index event_audit_idx on event (event_id desc) where audit;
create index event_age_idx on event (occurred_at) where not audit;

create sequence event_position_seq owned by event.position;

create function event_fixed() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        if old.audit or old.position is null then
            raise exception 'event %: audit events and undelivered events are kept', old.event_id using errcode = 'restrict_violation';
        end if;
        return old;
    end if;
    if old.position is not null
       or row(new.event_id, new.type, new.player_id, new.region_id, new.actor, new.audit, new.ref, new.data, new.occurred_at)
       is distinct from
       row(old.event_id, old.type, old.player_id, old.region_id, old.actor, old.audit, old.ref, old.data, old.occurred_at) then
        raise exception 'event %: events cannot change', old.event_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger event_fixed before update or delete on event for each row execute function event_fixed();

create table event_sink (
    sink            text        primary key,
    position        bigint      not null,
    lease_id        uuid,
    leased_until    timestamptz,
    failures        integer     not null,
    next_attempt_at timestamptz,
    last_error      text,
    updated_at      timestamptz not null,
    constraint event_sink_lease check ((lease_id is null) = (leased_until is null))
);

comment on table event_sink is 'How far each receiver of events has got. A server leases a sink while it delivers, so only one does at a time.';

create table grant_proposal (
    proposal_id     uuid        primary key,
    player_id       bigint      not null references player,
    region_id       smallint    not null references region,
    kind            text        not null,
    lines           text        not null,
    title           text,
    body            text,
    expires_at      timestamptz,
    reason          text,
    ticket_ref      text,
    state           text        not null,
    proposed_by     text        not null,
    proposed_at     timestamptz not null,
    decided_by      text,
    decided_at      timestamptz,
    decision_reason text,
    constraint grant_proposal_lines check (lines is json array),
    constraint grant_proposal_kind check (kind in ('GRANT', 'MAIL') and (kind = 'MAIL') = (title is not null)),
    constraint grant_proposal_state check (state in ('PROPOSED', 'APPROVED', 'REJECTED')
        and (state = 'PROPOSED') = (decided_by is null) and (decided_by is null) = (decided_at is null)),
    constraint grant_proposal_second_person check (state <> 'APPROVED' or decided_by <> proposed_by),
    constraint grant_proposal_player_in_region check ((player_id >> 48) = region_id)
);

comment on table grant_proposal is 'Grants and mail that one admin asked for and another must approve. Approving one makes the grant or sends the mail.';

create index grant_proposal_open_idx on grant_proposal (proposed_at) where state = 'PROPOSED';
create index grant_proposal_player_idx on grant_proposal (player_id, proposed_at desc);

create function grant_proposal_decided_once() returns trigger language plpgsql as $$
begin
    if old.state <> 'PROPOSED'
       or row(new.proposal_id, new.player_id, new.region_id, new.kind, new.lines, new.title, new.body, new.expires_at, new.reason,
              new.ticket_ref, new.proposed_by, new.proposed_at)
       is distinct from
       row(old.proposal_id, old.player_id, old.region_id, old.kind, old.lines, old.title, old.body, old.expires_at, old.reason,
           old.ticket_ref, old.proposed_by, old.proposed_at) then
        raise exception 'grant proposal %: only an open one can be decided, and nothing else can change', old.proposal_id
            using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger grant_proposal_decided_once before update on grant_proposal for each row execute function grant_proposal_decided_once();
create trigger grant_proposal_no_delete before delete on grant_proposal for each row execute function forbid_change();

-- what one admin gave in the last day, for the limits of their role
create index grant_record_actor_idx on grant_record (actor, created_at);
create index mail_actor_idx on mail (actor, created_at);
-- the last day's pulls, compared with their odds; rows arrive in time order
create index pull_created_idx on pull using brin (created_at);
