package com.sentinel.eval;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** The judge's assessment of a candidate root cause against the reference. */
public record JudgeVerdict(
        @NotNull @JsonPropertyDescription("CORRECT, PARTIAL or WRONG per the rubric") Verdict verdict,
        @DecimalMin("0.0") @DecimalMax("1.0") @JsonPropertyDescription("0.0 to 1.0") double score,
        @NotBlank @JsonPropertyDescription("One sentence explaining the verdict") String reason) {

    public enum Verdict { CORRECT, PARTIAL, WRONG }

    /** Only a fully correct root cause counts; PARTIAL is not good enough to act on. */
    public boolean correct() {
        return verdict == Verdict.CORRECT;
    }
}
