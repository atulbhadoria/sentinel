package com.sentinel.tools.readonly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/**
 * Spring AI returns an MCP tool's result as a JSON array of content blocks. This hands callers
 * the text the server produced instead, so agents see the untrusted-data block as written and
 * Sentinel's own code (verification) can parse it.
 */
final class McpTextResult implements ToolCallback {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ToolCallback delegate;

    McpTextResult(ToolCallback delegate) {
        this.delegate = delegate;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return text(delegate.call(toolInput));
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        return text(toolContext == null ? delegate.call(toolInput) : delegate.call(toolInput, toolContext));
    }

    static String text(String raw) {
        if (raw == null || !raw.startsWith("[")) {
            return raw;
        }
        try {
            JsonNode blocks = MAPPER.readTree(raw);
            StringBuilder out = new StringBuilder();
            for (JsonNode block : blocks) {
                // Spring AI may serialize blocks without "type"; a block with text and no other type is text.
                String type = block.path("type").asText("text");
                if (!"text".equals(type) || !block.hasNonNull("text")) {
                    return raw;
                }
                out.append(block.get("text").asText());
            }
            return out.toString();
        } catch (Exception e) {
            return raw;
        }
    }
}
