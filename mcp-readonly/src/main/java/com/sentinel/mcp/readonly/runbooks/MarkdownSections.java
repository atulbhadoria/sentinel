package com.sentinel.mcp.readonly.runbooks;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a markdown document into sections at level-2 headings, so each retrieved chunk is a
 * coherent piece of a runbook ("Symptoms", "Remediation", ...). Oversized sections are split on
 * paragraph boundaries.
 */
final class MarkdownSections {

    record Section(String title, String heading, String text) {
    }

    static final int MAX_CHARS = 2000;

    private MarkdownSections() {
    }

    static List<Section> split(String markdown) {
        String title = "";
        String heading = "";
        StringBuilder current = new StringBuilder();
        List<Section> sections = new ArrayList<>();
        for (String line : markdown.split("\\R", -1)) {
            if (line.startsWith("# ") && title.isEmpty()) {
                title = line.substring(2).strip();
                continue;
            }
            if (line.startsWith("## ")) {
                flush(sections, title, heading, current);
                heading = line.substring(3).strip();
                current = new StringBuilder();
                continue;
            }
            current.append(line).append('\n');
        }
        flush(sections, title, heading, current);
        return sections;
    }

    private static void flush(List<Section> out, String title, String heading, StringBuilder body) {
        String text = body.toString().strip();
        if (text.isEmpty()) {
            return;
        }
        String prefix = title + (heading.isEmpty() ? "" : " - " + heading) + "\n\n";
        StringBuilder chunk = new StringBuilder();
        for (String paragraph : text.split("\\n\\s*\\n")) {
            if (chunk.length() > 0 && chunk.length() + paragraph.length() > MAX_CHARS) {
                out.add(new Section(title, heading, prefix + chunk.toString().strip()));
                chunk = new StringBuilder();
            }
            chunk.append(paragraph).append("\n\n");
        }
        if (chunk.length() > 0) {
            out.add(new Section(title, heading, prefix + chunk.toString().strip()));
        }
    }
}
