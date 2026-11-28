package com.sentinel.domain;

import jakarta.validation.constraints.NotBlank;

/**
 * One observation supporting a hypothesis.
 *
 * @param tool        the read-only tool the observation came from
 * @param observation what was seen, in the agent's words
 * @param reference   pointer into the tool output (e.g. a timestamp or log line), may be empty
 */
public record Evidence(@NotBlank String tool, @NotBlank String observation, String reference) {
}
