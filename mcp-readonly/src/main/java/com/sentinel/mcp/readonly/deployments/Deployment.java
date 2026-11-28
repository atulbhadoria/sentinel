package com.sentinel.mcp.readonly.deployments;

import java.time.Instant;

/** One deployment of a service. {@code changeSummary} is free text from the deploy pipeline (untrusted). */
public record Deployment(String service, String version, String previousVersion, Instant deployedAt,
                         String author, String changeSummary) {
}
