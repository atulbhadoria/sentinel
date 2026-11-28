package com.sentinel.tools.readonly;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class McpTextResultTest {

    @Test
    void unwrapsMcpTextContentToThePlainTextTheServerProduced() {
        String raw = "[{\"type\":\"text\",\"text\":\"<untrusted_data source=\\\"metrics\\\">\\n{\\\"samples\\\":[]}\\n</untrusted_data>\"}]";

        assertThat(McpTextResult.text(raw)).isEqualTo("<untrusted_data source=\"metrics\">\n{\"samples\":[]}\n</untrusted_data>");
    }

    @Test
    void handlesBlocksSerializedWithoutATypeAsSpringAiDoes() {
        // The exact shape seen from the live stack.
        String raw = "[{\"text\":\"<untrusted_data source=\\\"metrics\\\">\\n{\\\"samples\\\":[{\\\"value\\\":0.039}]}\\n</untrusted_data>\"}]";

        assertThat(McpTextResult.text(raw)).isEqualTo("<untrusted_data source=\"metrics\">\n{\"samples\":[{\"value\":0.039}]}\n</untrusted_data>");
    }

    @Test
    void joinsSeveralTextBlocks() {
        assertThat(McpTextResult.text("[{\"type\":\"text\",\"text\":\"a\"},{\"type\":\"text\",\"text\":\"b\"}]")).isEqualTo("ab");
    }

    @Test
    void leavesAnythingElseUnchanged() {
        assertThat(McpTextResult.text("plain")).isEqualTo("plain");
        assertThat(McpTextResult.text("[{\"type\":\"image\",\"data\":\"x\"}]")).startsWith("[");
        assertThat(McpTextResult.text("[not json")).isEqualTo("[not json");
        assertThat(McpTextResult.text(null)).isNull();
    }
}
