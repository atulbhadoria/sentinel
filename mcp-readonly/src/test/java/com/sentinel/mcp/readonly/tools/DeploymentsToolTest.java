package com.sentinel.mcp.readonly.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sentinel.mcp.readonly.deployments.StubDeploymentHistory;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class DeploymentsToolTest {

    private final ObjectMapper mapper = JsonMapper.builder().findAndAddModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    private final DeploymentsTool tool = new DeploymentsTool(StubDeploymentHistory.load(
            new ClassPathResource("stubs/deployments.json"), mapper,
            Clock.fixed(Instant.parse("2026-11-28T12:00:00Z"), ZoneOffset.UTC)), mapper);

    @Test
    void returnsNewestFirstWithAbsoluteTimes() {
        String out = tool.recentDeployments("checkout");

        assertThat(out).startsWith("<untrusted_data source=\"deployments\">");
        assertThat(out.indexOf("v2.14.0")).isLessThan(out.indexOf("v2.13.1\",\"deployedAt"));
        assertThat(out).contains("\"deployedAt\":\"2026-11-28T11:34:00Z\"");
    }

    @Test
    void unknownServiceHasNoDeployments() {
        assertThat(tool.recentDeployments("unknown")).contains("\"deployments\":[]");
    }

    @Test
    void rejectsInvalidServiceNames() {
        assertThatThrownBy(() -> tool.recentDeployments("../../etc")).isInstanceOf(IllegalArgumentException.class);
    }
}
