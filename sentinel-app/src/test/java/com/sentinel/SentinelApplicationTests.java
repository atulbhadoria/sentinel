package com.sentinel;

import org.junit.jupiter.api.Test;
import com.sentinel.support.PostgresTestConfig;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** Guards the skeleton: the application context must start with no external services or keys. */
@SpringBootTest
@Import(PostgresTestConfig.class)
class SentinelApplicationTests {

    @Test
    void contextLoads() {
    }
}
