package io.github.jdubois.bootui.engine.vulnerabilities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class VexJsonTests {

    @Test
    void rewritesADocumentWithoutChangingItsValues() throws Exception {
        String source = "{\"b\":1.50e3,\"a\":[true,false,null,\"\\u00e9\\n\\\"\\ud83d\\ude00\"],\"c\":{}}";

        Object parsed = VexJson.parse(source);
        String written = VexJson.write(parsed);

        assertThat(written)
                .startsWith("{\n  \"b\": 1.50e3,\n  \"a\": [")
                .contains("\"é\\n\\\"😀\"")
                .endsWith("}\n");
        assertThat(VexJson.parse(written)).isEqualTo(parsed);
    }

    @Test
    void rejectsMalformedDocuments() {
        for (String invalid : List.of(
                "{\"a\":1,\"a\":2}",
                "{\"a\":1} x",
                "[01]",
                "[1.]",
                "{\"a\":\"\u0001\"}",
                "[\"\\x\"]",
                "{a:1}",
                "[".repeat(100) + "]".repeat(100))) {
            assertThatThrownBy(() -> VexJson.parse(invalid)).isInstanceOf(VexJson.SyntaxException.class);
        }
    }
}
