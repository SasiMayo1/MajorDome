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
    void noGuessWithoutEvidence() {
        assertNull(Language.detect("ok"));
        assertNull(Language.detect("demo-fail #3"));
    }
}
