package com.sentinel.mcp.readonly;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * MCP server for Sentinel's read-only investigation tools. It has no write path to any target
 * system: it reads telemetry and deployment history, and searches runbooks.
 */
@SpringBootApplication
public class ReadOnlyMcpServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReadOnlyMcpServerApplication.class, args);
    }
}
