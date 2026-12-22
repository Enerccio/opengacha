-- Changes to the rates of a published banner that one admin asked for and another must approve.

create table rate_change (
    change_id          uuid        primary key,
    banner_id          text        not null,
    region_id          smallint    not null,
    rate_table_id      text        not null,
    rate_table_version integer     not null,
    effective_from     timestamptz,
    reason             text        not null,
    state              text        not null,
    proposed_by        text        not null,
    proposed_at        timestamptz not null,
    decided_by         text,
    decided_at         timestamptz,
    decision_reason    text,
    binding_id         bigint      references banner_rate_binding,
    constraint rate_change_banner foreign key (banner_id, region_id) references banner_region (banner_id, region_id),
    constraint rate_change_table foreign key (rate_table_id, rate_table_version) references rate_table_version (rate_table_id, version),
    constraint rate_change_state check (state in ('PROPOSED', 'APPROVED', 'REJECTED')
        and (state = 'PROPOSED') = (decided_by is null) and (decided_by is null) = (decided_at is null)
        and (state = 'APPROVED') = (binding_id is not null)),
    constraint rate_change_second_person check (state <> 'APPROVED' or decided_by <> proposed_by)
);

comment on table rate_change is 'Requests to bind a published banner to another rate table version. Approving one creates the binding.';
comment on column rate_change.effective_from is 'When the new rates start; null for as soon as it is approved.';

create index rate_change_open_idx on rate_change (proposed_at) where state = 'PROPOSED';

create function rate_change_decided_once() returns trigger language plpgsql as $$
begin
    if old.state <> 'PROPOSED'
       or row(new.change_id, new.banner_id, new.region_id, new.rate_table_id, new.rate_table_version, new.effective_from, new.reason,
              new.proposed_by, new.proposed_at)
       is distinct from
       row(old.change_id, old.banner_id, old.region_id, old.rate_table_id, old.rate_table_version, old.effective_from, old.reason,
           old.proposed_by, old.proposed_at) then
        raise exception 'rate change %: only an open one can be decided, and nothing else can change', old.change_id
            using errcode = 'restrict_violation';
    end if;
    return new;
end
$$;

create trigger rate_change_decided_once before update on rate_change for each row execute function rate_change_decided_once();
create trigger rate_change_no_delete before delete on rate_change for each row execute function forbid_change();
