package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import io.jenkins.plugins.majordome.util.Json;
import org.junit.jupiter.api.Test;

class ScriptEditTest {

    private static String undo(String before, String after) throws Exception {
        JsonNode args = ScriptEdit.reverse(Json.parse("{\"job\":\"app\"}"), before, after);
        assertEquals("app", args.path("job").asText());
        return ScriptEdit.apply(after, args, "the text", "get_job_config");
    }

    /** The reverse of a change brings the text back exactly, wherever and however often it changed. */
    @Test
    void theReverseOfAChangeBringsTheTextBack() throws Exception {
        assertEquals("port = 5000", undo("port = 5000", "port = 5001"));
        String before = "<a>5000</a>\n<b>x</b>\n<c>5000</c>";
        assertEquals(before, undo(before, "<a>5001</a>\n<b>x</b>\n<c>5001</c>"), "a word replaced in two places");
        assertEquals("a\nremove me\nb", undo("a\nremove me\nb", "a\nb"), "a deletion");
        assertEquals("ab", undo("ab", "aXb"), "an insertion");
        assertEquals("x\nx\n", undo("x\nx\n", "x\nx\ny\n"), "the new text alone is not unique");
        assertEquals("node {\n  echo 1\n}\n", undo("node {\n  echo 1\n}\n", "node {\n  echo 2\n}\n"));
        // Deleted at the very end, before a final new line: no trimmed text gives it back exactly.
        org.junit.jupiter.api.Assertions.assertThrows(io.jenkins.plugins.majordome.tools.ToolException.class,
                () -> undo("keep this line\nand this", "keep this line\n"));
    }
}
