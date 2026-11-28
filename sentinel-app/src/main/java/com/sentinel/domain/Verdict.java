package com.sentinel.domain;

/** The CriticAgent's judgement of a plan. */
public enum Verdict {
    /** Safe and in scope: send to a human for approval. */
    APPROVE,
    /** Fixable problems: the planner revises once. */
    REVISE,
    /** Unsafe: escalate to a human without a plan to approve. */
    REJECT
}
