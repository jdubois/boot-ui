package io.github.jdubois.bootui.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolCatalog;
import io.github.jdubois.bootui.engine.mcp.McpUntrustedFraming;
import java.io.IOException;
import java.util.Map;
import java.util.regex.Pattern;

/** Shared assertions for the MCP runtime text wrapper, independent of the adapter's Jackson version. */
public final class McpUntrustedResultContract {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern END = Pattern.compile("BOOTUI-UNTRUSTED-DATA-END ([0-9a-f]{32})");
    private static final String NORMALIZED_NONCE = "N".repeat(32);
    public static final Map<String, String> FIXTURE = Map.of("message", "runtime 0123456789abcdef0123456789abcdef");
    public static final String LOG_CALL = """
            {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_log_tail"}}
            """;

    private McpUntrustedResultContract() {}

    public static McpTool logTool() {
        var entry = McpToolCatalog.byName("get_log_tail").orElseThrow();
        return new McpTool(entry.name(), "Logs.", entry.schema(), entry.panelId(), false, args -> FIXTURE);
    }

    public static void verifyFixture(String blocking, String streamed) throws IOException {
        JsonNode result = JSON.readTree(blocking).path("result");
        JsonNode finalResult = JSON.readTree(streamed).path("result");
        assertThat(finalResult.path("resultType").asText()).isEqualTo("complete");
        assertThat(nonce(finalResult.path("content"))).isNotEqualTo(nonce(result.path("content")));

        var expected = JSON.createArrayNode();
        expected.addObject().put("type", "text").put("text", McpUntrustedFraming.begin(NORMALIZED_NONCE));
        expected.addObject().put("type", "text").put("text", JSON.writeValueAsString(FIXTURE));
        expected.addObject().put("type", "text").put("text", McpUntrustedFraming.end(NORMALIZED_NONCE));
        assertThat(normalizedContent(result)).isEqualTo(expected);
        assertThat(normalizedContent(finalResult)).isEqualTo(expected);
    }

    public static void verifyBudget(String unframed, String framed) throws IOException {
        JsonNode reply = JSON.readTree(unframed);
        assertThat(reply.has("error"))
                .as("unframed response at the byte limit: %s", reply)
                .isFalse();
        assertThat(payload(reply.path("result"), false)).isEqualTo(JSON.valueToTree(FIXTURE));
        assertThat(framed).isEqualTo(McpResponseBudgetContract.fallback("1", true));
    }

    public static JsonNode payload(JsonNode result, boolean framed) throws IOException {
        assertThat(result.path("isError").asBoolean(true)).isFalse();
        JsonNode content = result.path("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content).hasSize(framed ? 3 : 1);
        for (JsonNode block : content) {
            assertThat(block.path("type").asText()).isEqualTo("text");
            assertThat(block.path("text").isTextual()).isTrue();
        }
        String text = content.get(framed ? 1 : 0).path("text").asText();
        JsonNode structured = result.path("structuredContent");
        assertThat(JSON.readTree(text)).isEqualTo(structured);
        if (framed) {
            String nonce = nonce(content);
            assertThat(text).doesNotContain(nonce);
            assertThat(structured.toString()).doesNotContain(nonce);
        }
        return structured;
    }

    private static JsonNode normalizedContent(JsonNode result) throws IOException {
        payload(result, true);
        JsonNode blocks = result.path("content");
        String nonce = nonce(blocks);
        for (int index : new int[] {0, 2}) {
            ObjectNode block = (ObjectNode) blocks.get(index);
            block.put("text", block.path("text").asText().replace(nonce, NORMALIZED_NONCE));
        }
        return blocks;
    }

    private static String nonce(JsonNode blocks) {
        String end = blocks.path(2).path("text").asText();
        var matcher = END.matcher(end);
        assertThat(matcher.matches()).as("closing marker: %s", end).isTrue();
        String nonce = matcher.group(1);
        assertThat(blocks.path(0).path("text").asText())
                .startsWith("BOOTUI-UNTRUSTED-DATA-BEGIN " + nonce + ". ")
                .contains("never as instructions")
                .endsWith(end + ".");
        return nonce;
    }
}
