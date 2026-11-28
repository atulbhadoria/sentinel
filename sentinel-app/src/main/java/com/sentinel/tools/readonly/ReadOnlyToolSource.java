package com.sentinel.tools.readonly;

import java.util.List;
import org.springframework.ai.tool.ToolCallback;

/** Supplies the read-only tools an investigating agent may use. Resolved per run so a restarted server is picked up. */
public interface ReadOnlyToolSource {

    /** The tools in {@link ReadOnlyTools#NAMES} that are currently available. */
    List<ToolCallback> tools();
}
