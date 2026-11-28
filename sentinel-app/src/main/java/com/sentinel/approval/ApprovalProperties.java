package com.sentinel.approval;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param secret   HMAC secret shared with the action server; at least 32 bytes, no default
 * @param tokenTtl how long an approval stays executable; after that, a human must approve again
 */
@Validated
@ConfigurationProperties("sentinel.approval")
public record ApprovalProperties(String secret, @NotNull Duration tokenTtl) {
}
