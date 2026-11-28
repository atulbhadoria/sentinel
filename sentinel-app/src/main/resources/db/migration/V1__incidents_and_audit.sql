-- Incidents: one row per investigation. Agent outputs are checkpointed as JSON so an
-- investigation resumes from its last completed step after a restart.
create table incidents (
    id           uuid primary key,
    fingerprint  text        not null,
    source       text        not null,
    severity     text,
    status       text        not null,
    raw_payload  text        not null,
    canonical    jsonb       not null,
    triage       jsonb,
    hypothesis   jsonb,
    plan         jsonb,
    critique     jsonb,
    attempts     int         not null default 0,
    last_error   text,
    created_at   timestamptz not null,
    updated_at   timestamptz not null
);

-- At most one open investigation per fingerprint: repeated firings attach to it. Enforced by
-- the database so concurrent duplicate alerts cannot race into two investigations.
create unique index incidents_one_open_per_fingerprint on incidents (fingerprint)
    where status not in ('RESOLVED', 'FAILED', 'IGNORED', 'REJECTED', 'ESCALATED');

create index incidents_status on incidents (status);

create table incident_timeline (
    id           bigserial   primary key,
    incident_id  uuid        not null references incidents (id),
    at           timestamptz not null,
    step         text        not null,
    detail       text        not null
);

create index incident_timeline_incident on incident_timeline (incident_id, id);

-- Append-only audit trail. No foreign key: an audit write must never fail because of
-- the state of another table.
create table audit_log (
    id           uuid        primary key,
    incident_id  uuid,
    actor        text        not null,
    what         text        not null,
    at           timestamptz not null,
    why          text        not null default '',
    before_state text        not null default '',
    after_state  text        not null default ''
);

create index audit_log_incident on audit_log (incident_id, at);

-- The application may append to the audit log, never rewrite it.
create function audit_log_is_append_only() returns trigger language plpgsql as $$
begin
    raise exception 'audit_log is append-only';
end;
$$;

create trigger audit_log_no_update before update or delete on audit_log
    for each row execute function audit_log_is_append_only();
