package com.sentinel.mcp.readonly.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.UntrustedContent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

/** Read-only investigation tool: semantic search over runbooks and past postmortems (RAG). */
public class RunbookSearchTool {

    static final int TOP_K = 4;
    static final int MAX_CHUNK_CHARS = 1500;
    static final int MIN_QUERY = 3;
    static final int MAX_QUERY = 300;

    private final VectorStore store;
    private final ObjectMapper mapper;

    public RunbookSearchTool(VectorStore store, ObjectMapper mapper) {
        this.store = store;
        this.mapper = mapper;
    }

    @Tool(name = "searchRunbooks", resultConverter = PlainTextResultConverter.class, description = """
            Read-only. Semantic search over operational runbooks and past incident postmortems. \
            Returns the 4 most relevant sections with their source document. Describe the symptom or \
            suspected cause, e.g. "database connection pool exhausted".""")
    public String searchRunbooks(
            @ToolParam(description = "What to look for: a symptom or suspected cause, 3 to 300 characters") String query) {
        String q = query == null ? "" : query.strip();
        if (q.length() < MIN_QUERY || q.length() > MAX_QUERY) {
            throw new IllegalArgumentException("query must be 3 to 300 characters");
        }
        List<Document> hits = store.similaritySearch(SearchRequest.builder().query(q).topK(TOP_K).build());
        List<Map<String, Object>> results = hits.stream().map(RunbookSearchTool::toResult).toList();
        try {
            return UntrustedContent.wrap("runbooks", mapper.writeValueAsString(Map.of("query", q, "results", results)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize search results", e);
        }
    }

    private static Map<String, Object> toResult(Document doc) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", doc.getMetadata().getOrDefault("source", ""));
        result.put("kind", doc.getMetadata().getOrDefault("kind", ""));
        result.put("title", doc.getMetadata().getOrDefault("title", ""));
        result.put("section", doc.getMetadata().getOrDefault("section", ""));
        result.put("score", doc.getScore() == null ? null : Math.round(doc.getScore() * 1000) / 1000.0);
        String text = doc.getText() == null ? "" : doc.getText();
        result.put("text", text.length() <= MAX_CHUNK_CHARS ? text : text.substring(0, MAX_CHUNK_CHARS) + "...[truncated]");
        return result;
    }
}
