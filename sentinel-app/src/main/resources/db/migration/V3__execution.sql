-- Execution state per approved step. The approval token is single-use: cleared once its step has run.
alter table approved_actions alter column approval_token drop not null;
alter table approved_actions add column status      text not null default 'PENDING'
    check (status in ('PENDING', 'EXECUTED', 'FAILED', 'SKIPPED'));
alter table approved_actions add column result      text;
alter table approved_actions add column executed_at timestamptz;
