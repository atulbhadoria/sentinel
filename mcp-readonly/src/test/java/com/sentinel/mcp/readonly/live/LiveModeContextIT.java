package com.sentinel.mcp.readonly.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.sentinel.mcp.readonly.PgVectorTestConfig;
import com.sentinel.mcp.readonly.deployments.DeploymentHistory;
import com.sentinel.mcp.readonly.telemetry.LogSource;
import com.sentinel.mcp.readonly.telemetry.MetricsSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** The server wires up in live telemetry mode (the docker compose configuration), not only with stubs. */
@SpringBootTest(properties = {"spring.ai.model.embedding=none", "sentinel.telemetry.mode=live",
        "sentinel.rag.ingest-on-startup=false"})
@Import(PgVectorTestConfig.class)
class LiveModeContextIT {

    @Autowired
    MetricsSource metrics;

    @Autowired
    LogSource logs;

    @Autowired
    DeploymentHistory deployments;

    @Test
    void usesTheLiveSources() {
        assertThat(metrics).isInstanceOf(PrometheusMetricsSource.class);
        assertThat(logs).isNotNull();
        assertThat(deployments).isNotNull();
    }
}
