package com.sentinel.mcp.readonly;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Real Postgres with pgvector (Testcontainers) and a fake embedding model: integration tests run free. */
@TestConfiguration(proxyBeanMethods = false)
public class PgVectorTestConfig {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg16")
                .asCompatibleSubstituteFor("postgres"));
    }

    @Bean
    EmbeddingModel embeddingModel() {
        return new FakeEmbeddingModel();
    }
}
