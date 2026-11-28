package com.sentinel.approval;

/** The decision does not apply: the incident is not waiting for approval, or the plan has changed. */
public class ApprovalConflictException extends RuntimeException {

    public ApprovalConflictException(String message) {
        super(message);
    }
}
