package com.sentinel;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Application-wide infrastructure beans. */
@Configuration(proxyBeanMethods = false)
public class AppConfig {

    /** Injected wherever time matters, so tests can fix it. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
