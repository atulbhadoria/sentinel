package com.sentinel.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.Identifiers;
import com.sentinel.common.TimeWindow;
import com.sentinel.common.UntrustedContent;
import com.sentinel.tools.readonly.ReadOnlyToolSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

/**
 * The four read-only tools over one golden case's telemetry. Output has the same shape as the
 * real tools and is fully deterministic (relative times, no clock), so recorded runs replay
 * exactly. Runbook search is keyword-based over demo/runbooks, so the eval needs no embeddings.
 */
public class EvalTools {

    private final GoldenCase golden;
    private final ObjectMapper mapper;
    private final List<Map<String, String>> runbookSections;

    public EvalTools(GoldenCase golden, ObjectMapper mapper, Path runbooks) {
        this.golden = golden;
        this.mapper = mapper;
        this.runbookSections = sections(runbooks);
    }

    public ReadOnlyToolSource source() {
        ToolCallback[] callbacks = MethodToolCallbackProvider.builder().toolObjects(this).build().getToolCallbacks();
        return () -> List.of(callbacks);
    }

    public static final class PlainText implements org.springframework.ai.tool.execution.ToolCallResultConverter {
        @Override
        public String convert(Object result, java.lang.reflect.Type returnType) {
            return String.valueOf(result);
        }
    }

    @Tool(name = "queryMetrics", resultConverter = PlainText.class, description = """
            Read-only. Returns time-series samples (oldest first) of one metric for one service over a recent window.""")
    public String queryMetrics(@ToolParam(description = "Service name") String service,
                               @ToolParam(description = "Metric name") String metric,
                               @ToolParam(description = "Look-back window like 30m, max 24h") String window) {
        requireService(service);
        TimeWindow.parse(window);
        List<Double> values = service.equals(golden.alert().service())
                ? golden.telemetry().metrics().getOrDefault(metric, List.of()) : List.of();
        List<Map<String, Object>> samples = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            samples.add(Map.of("minutesAgo", (values.size() - 1 - i) * 5, "value", values.get(i)));
        }
        return wrap("metrics", ordered("service", service, "metric", metric, "window", window, "samples", samples));
    }

    @Tool(name = "fetchLogs", resultConverter = PlainText.class, description = """
            Read-only. Returns recent log lines (oldest first) for one service at or above a level.""")
    public String fetchLogs(@ToolParam(description = "Service name") String service,
                            @ToolParam(description = "Minimum level: DEBUG, INFO, WARN or ERROR") String level,
                            @ToolParam(description = "Look-back window like 30m, max 24h") String window) {
        requireService(service);
        TimeWindow.parse(window);
        List<String> order = List.of("DEBUG", "INFO", "WARN", "ERROR");
        int min = order.indexOf(level.toUpperCase(Locale.ROOT));
        if (min < 0) {
            throw new IllegalArgumentException("level must be DEBUG, INFO, WARN or ERROR, got: " + level);
        }
        List<GoldenCase.LogEntry> lines = service.equals(golden.alert().service()) ? golden.telemetry().logs().stream()
                .filter(l -> order.indexOf(l.level()) >= min).toList() : List.of();
        return wrap("logs", ordered("service", service, "lines", lines));
    }

    @Tool(name = "recentDeployments", resultConverter = PlainText.class, description = """
            Read-only. Returns the most recent deployments of one service, newest first.""")
    public String recentDeployments(@ToolParam(description = "Service name") String service) {
        requireService(service);
        return wrap("deployments", ordered("service", service, "deployments",
                service.equals(golden.alert().service()) ? golden.telemetry().deployments() : List.of()));
    }

    @Tool(name = "searchRunbooks", resultConverter = PlainText.class, description = """
            Read-only. Search over operational runbooks and past incident postmortems.""")
    public String searchRunbooks(@ToolParam(description = "What to look for, 3 to 300 characters") String query) {
        if (query == null || query.strip().length() < 3 || query.length() > 300) {
            throw new IllegalArgumentException("query must be 3 to 300 characters");
        }
        Set<String> words = words(query);
        List<Map<String, String>> top = runbookSections.stream()
                .sorted(Comparator.<Map<String, String>>comparingLong(s -> -overlap(words, s.get("text")))
                        .thenComparing(s -> s.get("source") + s.get("section")))
                .limit(3).toList();
        return wrap("runbooks", ordered("query", query, "results", top));
    }

    private static long overlap(Set<String> words, String text) {
        Set<String> other = words(text);
        return words.stream().filter(other::contains).count();
    }

    private static Set<String> words(String text) {
        return Stream.of(text.toLowerCase(Locale.ROOT).split("[^a-z0-9.-]+")).filter(w -> w.length() > 3).collect(Collectors.toSet());
    }

    private static List<Map<String, String>> sections(Path root) {
        List<Map<String, String>> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                String source = root.relativize(f).toString();
                String heading = "";
                StringBuilder body = new StringBuilder();
                for (String line : Files.readAllLines(f)) {
                    if (line.startsWith("## ")) {
                        if (body.length() > 0) {
                            out.add(Map.of("source", source, "section", heading, "text", body.toString().strip()));
                        }
                        heading = line.substring(3).strip();
                        body = new StringBuilder();
                    } else if (!line.startsWith("# ")) {
                        body.append(line).append('\n');
                    }
                }
                if (body.length() > 0) {
                    out.add(Map.of("source", source, "section", heading, "text", body.toString().strip()));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    private static void requireService(String service) {
        if (service == null || !service.matches(Identifiers.SERVICE)) {
            throw new IllegalArgumentException("invalid service name: " + service);
        }
    }

    private static Map<String, Object> ordered(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private String wrap(String source, Map<String, Object> value) {
        try {
            return UntrustedContent.wrap(source, mapper.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
