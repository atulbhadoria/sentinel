-- Every model call, so cost and tokens can be reported per incident and per agent.
create table llm_usage (
    id                bigserial   primary key,
    incident_id       uuid,
    agent             text        not null,
    model             text        not null,
    prompt_tokens     int         not null,
    completion_tokens int         not null,
    cost_usd          numeric(12, 6) not null,
    at                timestamptz not null
);

create index llm_usage_incident on llm_usage (incident_id);
