-- Staff who sign in with a password kept here, and the changes to them that a second admin must approve.

create table staff_user (
    name                 text        primary key,
    roles                text[]      not null,
    password_hash        text,
    setup_code_hash      text,
    setup_code_until     timestamptz,
    disabled             boolean     not null,
    credentials_version  integer     not null,
    created_at           timestamptz not null,
    updated_at           timestamptz not null,
    constraint staff_user_name check (name ~ '^[a-z0-9][a-z0-9._@+-]{0,63}$'),
    constraint staff_user_roles check (cardinality(roles) > 0),
    constraint staff_user_setup_code check ((setup_code_hash is null) = (setup_code_until is null))
);

comment on table staff_user is 'Operators who sign in with a password. Never deleted: their names are in the audit log.';
comment on column staff_user.setup_code_hash is 'SHA-256 of the one-time code with which they choose a password.';
comment on column staff_user.credentials_version is 'Goes up with every change, which ends the sessions from before.';

create table staff_change (
    change_id       uuid        primary key,
    name            text        not null,
    action          text        not null,
    roles           text[],
    reason          text        not null,
    state           text        not null,
    proposed_by     text        not null,
    proposed_at     timestamptz not null,
    decided_by      text,
    decided_at      timestamptz,
    decision_reason text,
    constraint staff_change_action check (action in ('CREATE', 'ROLES', 'RESET_PASSWORD', 'ENABLE')
        and (action in ('CREATE', 'ROLES')) = (roles is not null)),
    constraint staff_change_state check (state in ('PROPOSED', 'APPROVED', 'REJECTED')
        and (state = 'PROPOSED') = (decided_by is null) and (decided_by is null) = (decided_at is null)),
    constraint staff_change_second_person check (state <> 'APPROVED' or (decided_by <> proposed_by and decided_by <> name))
);

comment on table staff_change is 'Requests to create a staff user or to give one access. One admin alone could otherwise create their own second person.';

create index staff_change_open_idx on staff_change (proposed_at) where state = 'PROPOSED';

create function staff_change_decided_once() returns trigger language plpgsql as $$
begin
    if old.state <> 'PROPOSED'
       or row(new.change_id, new.name, new.action, new.roles, new.reason, new.proposed_by, new.proposed_at)
       is distinct from
       row(old.change_id, old.name, old.action, old.roles, old.reason, old.proposed_by, old.proposed_at) then
        raise exception 'staff change %: only the decision can be added, once', old.change_id using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger staff_change_decided_once before update on staff_change for each row execute function staff_change_decided_once();
