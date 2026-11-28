package com.sentinel.agents;

/** The diagnosis could not be completed (budget exhausted, model returned no answer, ...). */
public class DiagnosisException extends RuntimeException {

    public DiagnosisException(String message) {
        super(message);
    }
}
