package com.sentinel.intake;

import com.sentinel.agents.DiagnosisException;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.orchestrator.DiagnosisRunner.DiagnosisFailedException;
import java.net.URI;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;

/** Maps pipeline failures to RFC 9457 problem responses that name the incident. */
@RestControllerAdvice
public class ApiErrors {

    @ExceptionHandler(DiagnosisFailedException.class)
    ProblemDetail diagnosisFailed(DiagnosisFailedException e) {
        Throwable cause = e.getCause();
        ProblemDetail problem;
        if (cause instanceof InvalidAgentOutputException) {
            problem = problem(HttpStatus.BAD_GATEWAY, "agent-output-invalid", "Agent output rejected by guardrails", cause);
        } else if (cause instanceof DiagnosisException) {
            problem = problem(HttpStatus.BAD_GATEWAY, "diagnosis-incomplete", "Diagnosis could not be completed", cause);
        } else if (cause instanceof NonTransientAiException || cause instanceof TransientAiException
                || cause instanceof ResourceAccessException) {
            problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                    "The LLM provider could not be reached or rejected the request. Check network access, the API key and credit.");
            problem.setType(URI.create("urn:sentinel:problem:llm-unavailable"));
            problem.setTitle("LLM provider unavailable");
        } else {
            problem = problem(HttpStatus.INTERNAL_SERVER_ERROR, "diagnosis-error", "Diagnosis failed", cause);
        }
        problem.setProperty("incidentId", e.incident().id());
        problem.setProperty("timeline", e.incident().timeline());
        return problem;
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, Throwable cause) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, cause.getMessage());
        problem.setType(URI.create("urn:sentinel:problem:" + type));
        problem.setTitle(title);
        return problem;
    }
}
