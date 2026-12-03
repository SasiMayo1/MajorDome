package io.jenkins.plugins.majordome.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class LanguageTest {

    @Test
    void detectsTheBenchmarkQuestions() {
        assertEquals("Italian", Language.detect("Perché è fallita questa build?"));
        assertEquals("Italian", Language.detect("Fai partire una build di demo-ok"));
        assertEquals("Italian", Language.detect("Riassumi il log di questa build"));
        assertEquals("Italian", Language.detect("Com'è andata l'ultima build di backend?"));
        assertEquals("English", Language.detect("Please start a build of demo-okk"));
        assertEquals("English", Language.detect("Which jobs are currently failing?"));
        assertEquals("German", Language.detect("Warum ist der letzte Build nicht grün?"));
    }

    @Test
    void spanishSlipsOfSmallModelsAreReplaced() {
        // Seen in the benchmark with qwen2.5:3b.
        assertEquals("Sto cercando di analizzare la build #2.", Language.withoutSpanishSlips("Para, sto cercando di analizzare la build #2."));
        assertEquals("Il job \"demo-ok\" non ha parametri.", Language.withoutSpanishSlips("El job \"demo-ok\" non ha parametri."));
        assertEquals("Potresti indicarmi il job? Per farlo basta il nome.",
                Language.withoutSpanishSlips("Podrresti indicarmi il job? Para farlo basta il nome."));
        // Code is left as it is.
        assertEquals("Usa `para el` e\n```\ndef para = 1\n```\nper esempio",
                Language.withoutSpanishSlips("Usa `para el` e\n```\ndef para = 1\n```\npara ejemplo"));
        assertEquals("Tutto a posto.", Language.withoutSpanishSlips("Tutto a posto."));
    }

    @Test
    void noGuessWithoutEvidence() {
        assertNull(Language.detect("ok"));
        assertNull(Language.detect("demo-fail #3"));
    }
}
