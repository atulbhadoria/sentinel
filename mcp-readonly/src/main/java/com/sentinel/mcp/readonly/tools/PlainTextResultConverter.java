package com.sentinel.mcp.readonly.tools;

import java.lang.reflect.Type;
import org.springframework.ai.tool.execution.ToolCallResultConverter;

/**
 * Passes a tool's String result to the model unchanged. The default converter JSON-encodes
 * strings, which would hand the model escaped text instead of the untrusted-data block.
 */
public final class PlainTextResultConverter implements ToolCallResultConverter {

    @Override
    public String convert(Object result, Type returnType) {
        return result == null ? "" : result.toString();
    }
}
