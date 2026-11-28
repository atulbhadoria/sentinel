package com.sentinel.support;

import com.sentinel.tools.readonly.ReadOnlyToolSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the MCP-backed tool source with in-process fakes, so app tests need no running tool server. */
@TestConfiguration(proxyBeanMethods = false)
public class FakeReadOnlyToolsConfig {

    @Bean
    @Primary
    ReadOnlyToolSource fakeReadOnlyToolSource() {
        return FakeReadOnlyTools.source();
    }
}
