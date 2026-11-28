package com.sentinel.tools.readonly;

import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/** UP when every allowlisted read-only tool is reachable over MCP; shows which are missing otherwise. */
@Component("readOnlyTools")
public class ReadOnlyToolsHealthIndicator implements HealthIndicator {

    private final ReadOnlyToolSource source;

    public ReadOnlyToolsHealthIndicator(ReadOnlyToolSource source) {
        this.source = source;
    }

    @Override
    public Health health() {
        try {
            Set<String> available = source.tools().stream()
                    .map(t -> t.getToolDefinition().name())
                    .collect(Collectors.toCollection(TreeSet::new));
            Set<String> missing = new TreeSet<>(ReadOnlyTools.NAMES);
            missing.removeAll(available);
            return (missing.isEmpty() ? Health.up() : Health.down())
                    .withDetail("available", available)
                    .withDetail("missing", missing)
                    .build();
        } catch (RuntimeException e) {
            return Health.down(e).build();
        }
    }
}
