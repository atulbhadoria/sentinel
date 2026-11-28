package com.sentinel.tools.readonly;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.support.FakeReadOnlyTools;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;

/**
 * Consumer side of the read-only tool contract. mcp-readonly's ReadOnlyMcpServerIT checks the
 * provider side against the same file.
 */
class ReadOnlyToolContractTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void appAllowlistMatchesTheContract() throws Exception {
        assertThat(ReadOnlyTools.NAMES).containsExactlyInAnyOrderElementsOf(contract().keySet());
    }

    @Test
    void testFakesMatchTheContractSoTheyCannotDriftFromTheServer() throws Exception {
        Map<String, List<String>> fakes = new TreeMap<>();
        for (ToolCallback tool : FakeReadOnlyTools.source().tools()) {
            JsonNode schema = mapper.readTree(tool.getToolDefinition().inputSchema());
            List<String> params = new ArrayList<>();
            schema.get("properties").fieldNames().forEachRemaining(params::add);
            fakes.put(tool.getToolDefinition().name(), params);
        }

        Map<String, List<String>> contract = contract();
        assertThat(fakes.keySet()).isEqualTo(contract.keySet());
        contract.forEach((name, params) -> assertThat(fakes.get(name)).containsExactlyInAnyOrderElementsOf(params));
    }

    private Map<String, List<String>> contract() throws Exception {
        JsonNode root = mapper.readTree(new ClassPathResource("contracts/readonly-tools.json").getInputStream());
        Map<String, List<String>> out = new TreeMap<>();
        root.get("tools").forEach(t -> {
            List<String> params = new ArrayList<>();
            t.get("parameters").forEach(p -> params.add(p.asText()));
            out.put(t.get("name").asText(), params);
        });
        return out;
    }
}
