package com.sentinel.mcp.readonly.deployments;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.Resource;

/** Deployment history from a JSON fixture, with times relative to now. */
public class StubDeploymentHistory implements DeploymentHistory {

    record Entry(String version, String previousVersion, long deployedSecondsAgo, String author, String changeSummary) {
    }

    private final Map<String, List<Entry>> byService;
    private final Clock clock;

    public StubDeploymentHistory(Map<String, List<Entry>> byService, Clock clock) {
        this.byService = Map.copyOf(byService);
        this.clock = clock;
    }

    public static StubDeploymentHistory load(Resource fixture, ObjectMapper mapper, Clock clock) {
        try (InputStream in = fixture.getInputStream()) {
            Map<String, List<Entry>> data = mapper.readValue(in,
                    mapper.getTypeFactory().constructMapType(Map.class,
                            mapper.getTypeFactory().constructType(String.class),
                            mapper.getTypeFactory().constructCollectionType(List.class, Entry.class)));
            return new StubDeploymentHistory(data, clock);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot load deployment fixture " + fixture, e);
        }
    }

    @Override
    public List<Deployment> recent(String service, int limit) {
        Instant now = clock.instant();
        return byService.getOrDefault(service, List.of()).stream()
                .sorted(Comparator.comparingLong(Entry::deployedSecondsAgo))
                .limit(limit)
                .map(e -> new Deployment(service, e.version(), e.previousVersion(),
                        now.minusSeconds(e.deployedSecondsAgo()), e.author(), e.changeSummary()))
                .toList();
    }
}
