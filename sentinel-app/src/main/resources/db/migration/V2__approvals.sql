-- A human decision on one specific plan. A revised plan has a new id and needs a new decision.
create table approvals (
    id          uuid        primary key,
    incident_id uuid        not null references incidents (id),
    plan_id     uuid        not null,
    decision    text        not null check (decision in ('APPROVED', 'REJECTED')),
    approver    text        not null,
    comment     text        not null default '',
    decided_at  timestamptz not null,
    unique (incident_id, plan_id)
);

-- Each step of an approved plan, with the signed token the action server will demand.
create table approved_actions (
    incident_id     uuid        not null references incidents (id),
    plan_id         uuid        not null,
    step            int         not null,
    action          text        not null,
    parameters      jsonb       not null,
    idempotency_key text        not null unique,
    blast_radius    int         not null,
    approval_token  text        not null,
    expires_at      timestamptz not null,
    primary key (incident_id, plan_id, step)
);
