package com.sentinel.mcp.readonly.runbooks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

/**
 * Loads markdown runbooks and postmortems into the vector store. Idempotent: each document's
 * previous chunks are deleted before its current chunks are added, and chunk ids are derived from
 * source and content, so re-running ingestion converges on the files on disk.
 */
public class RunbookIngestor {

    private static final Logger log = LoggerFactory.getLogger(RunbookIngestor.class);

    private final VectorStore store;

    public RunbookIngestor(VectorStore store) {
        this.store = store;
    }

    /** Ingests every {@code .md} file under {@code root}; returns the number of chunks stored. */
    public int ingest(Path root) {
        if (!Files.isDirectory(root)) {
            log.warn("runbook directory {} not found; runbook search will return no results", root);
            return 0;
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(p -> p.toString().endsWith(".md")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list runbooks in " + root, e);
        }
        int total = 0;
        for (Path file : files) {
            total += ingestFile(root, file);
        }
        log.info("ingested {} chunks from {} documents under {}", total, files.size(), root);
        return total;
    }

    private int ingestFile(Path root, Path file) {
        String source = root.relativize(file).toString().replace('\\', '/');
        String kind = source.startsWith("postmortems/") ? "postmortem" : "runbook";
        String markdown;
        try {
            markdown = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
        List<Document> docs = new ArrayList<>();
        List<MarkdownSections.Section> sections = MarkdownSections.split(markdown);
        for (int i = 0; i < sections.size(); i++) {
            MarkdownSections.Section s = sections.get(i);
            String id = UUID.nameUUIDFromBytes((source + "#" + i + "#" + s.text()).getBytes(StandardCharsets.UTF_8)).toString();
            docs.add(new Document(id, s.text(), Map.of(
                    "source", source, "kind", kind, "title", s.title(), "section", s.heading(), "chunk", i)));
        }
        store.delete(new FilterExpressionBuilder().eq("source", source).build());
        if (!docs.isEmpty()) {
            store.add(docs);
        }
        return docs.size();
    }
}
