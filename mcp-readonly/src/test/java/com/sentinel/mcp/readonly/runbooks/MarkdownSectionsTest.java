package com.sentinel.mcp.readonly.runbooks;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MarkdownSectionsTest {

    @Test
    void splitsAtLevelTwoHeadingsAndPrefixesTitleAndHeading() {
        List<MarkdownSections.Section> sections = MarkdownSections.split("""
                # Pool exhaustion

                ## Symptoms
                Latency rises.

                ## Remediation
                Roll back.
                """);

        assertThat(sections).hasSize(2);
        assertThat(sections.get(0).heading()).isEqualTo("Symptoms");
        assertThat(sections.get(0).text()).isEqualTo("Pool exhaustion - Symptoms\n\nLatency rises.");
        assertThat(sections.get(1).title()).isEqualTo("Pool exhaustion");
    }

    @Test
    void keepsTextBeforeTheFirstHeading() {
        List<MarkdownSections.Section> sections = MarkdownSections.split("# T\nIntro line.\n## A\nBody");

        assertThat(sections).extracting(MarkdownSections.Section::heading).containsExactly("", "A");
    }

    @Test
    void splitsOversizedSectionsOnParagraphBoundaries() {
        String para = "word ".repeat(300).strip();
        List<MarkdownSections.Section> sections = MarkdownSections.split("# T\n## Big\n" + para + "\n\n" + para + "\n\n" + para);

        assertThat(sections).hasSizeGreaterThan(1);
        assertThat(sections).allMatch(s -> s.text().startsWith("T - Big\n\n"));
    }

    @Test
    void emptyDocumentHasNoSections() {
        assertThat(MarkdownSections.split("")).isEmpty();
    }
}
