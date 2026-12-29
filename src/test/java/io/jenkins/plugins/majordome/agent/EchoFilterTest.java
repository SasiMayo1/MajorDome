package io.jenkins.plugins.majordome.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class EchoFilterTest {

    private static String streamed(String... deltas) {
        StringBuilder out = new StringBuilder();
        EchoFilter f = new EchoFilter(out::append);
        for (String d : deltas) {
            f.accept(d);
        }
        f.flush();
        return out.toString();
    }

    @Test
    void dropsCopiedNotesFromStreamedText() {
        // The reply qwen2.5:3b actually wrote in the benchmark.
        assertEquals("Ho creato una proposta.",
                streamed("[Major", "Dome: Write a message to the user in Italian.]\n", "Major", "Dome: Ho creato", " una proposta."));
        assertEquals("ok\nfine", streamed("ok\n[MajorDome: reply in Italian.]\nfine"));
    }

    @Test
    void aToolResultCopiedAsTheReplyIsDropped() {
        // admin-find-jobs-it in the benchmark: the whole reply was the tool result, unclosed.
        assertEquals("", EchoFilter.strip("<tool_response>\n{\"text\":\"registry.example.com\",\"jobs\":[]}"));
        assertEquals("Lo usa pipe-deploy.",
                EchoFilter.strip("<tool_response>{\"jobs\":[]}</tool_response>\nLo usa pipe-deploy."));
    }

    @Test
    void leavesOrdinaryTextAlone() {
        for (String text : List.of("Ma certo", "MajorDome is ready", "[link](x)", "M", "a [MajorDome:x] b")) {
            assertEquals(text, streamed(text.split("(?<=.)", -1)), text);
        }
    }

    @Test
    void stripsWholeReplies() {
        assertEquals("Ho creato una proposta.",
                EchoFilter.strip("[MajorDome: Write a message to the user in Italian.]\nMajorDome: Ho creato una proposta."));
    }
}
