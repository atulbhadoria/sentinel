package com.sentinel.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the MCP action client with a recording fake. */
@TestConfiguration(proxyBeanMethods = false)
public class FakeActionClientConfig {

    @Bean
    @Primary
    FakeActionClient fakeActionClient() {
        return new FakeActionClient();
    }
}
