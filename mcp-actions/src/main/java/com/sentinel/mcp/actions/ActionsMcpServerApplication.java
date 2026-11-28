package com.sentinel.mcp.actions;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * MCP server for Sentinel's state-changing actions. Every non-dry-run call must carry an approval
 * token signed by Sentinel when a human approved the plan; there is no other way to act.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ActionsMcpServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ActionsMcpServerApplication.class, args);
    }
}
