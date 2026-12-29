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
        assertEquals("Italian", Language.detect("Perché demo-fail fallisce?"));
        assertEquals("Italian", Language.detect("demo-fail è fallita, perchè?"));
        assertEquals("Italian", Language.detect("perché pipe-deploy è rotto?"));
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
        assertEquals("Questa è la build #1 del job injected.", Language.withoutSpanishSlips("Esta è la build #1 del job injected."));
        assertEquals("Tutto a posto.", Language.withoutSpanishSlips("Tutto a posto."));
        // Names are left alone: a job como-server, a folder para/deploy, a file el.yaml.
        assertEquals("Il job como-server e para/deploy usano el.yaml, come detto.",
                Language.withoutSpanishSlips("El job como-server e para/deploy usano el.yaml, como detto."));
    }

    @Test
    void aPastedLogDoesNotDecideTheLanguage() {
        String pasted = "mi spieghi questo errore?\n"
                + "15:26:33  Selected Git installation does not exist. Using Default\n"
                + "15:26:33  ERROR: Error cloning remote repo 'origin'\n"
                + "hudson.plugins.git.GitException: Command \"git fetch\" returned status code 128:\n"
                + "stderr: fatal: detected dubious ownership in repository at '/home/jenkins/agent/workspace/x'\n"
                + "To add an exception for this directory, call:\n"
                + "\tgit config --global --add safe.directory /home/jenkins/agent/workspace/x\n"
                + "\tat PluginClassLoader for git-client//org.jenkinsci.plugins.gitclient.CliGitAPIImpl.launchCommandIn(CliGitAPIImpl.java:2852)\n"
                + "```\nthe build is failing and this is the log of it\n```";
        assertEquals("Italian", Language.detect(Language.userWords(pasted)));
        assertEquals("Why is it failing?\n", Language.userWords("Why is it failing?\n    at foo.Bar.baz(Bar.java:3)"));
    }

    @Test
    void aMavenErrorIsPastedToo() {
        // In the benchmark the Maven line, longer and in English, made the reply English.
        String maven = "la build si ferma così, cosa devo fare?\n[ERROR] Failed to execute goal on project shop-api:"
                + " Could not resolve dependencies for project com.acme:shop-api:jar:1.4.0: Could not transfer artifact"
                + " from/to acme-nexus: PKIX path building failed: unable to find valid certification path to requested target";
        assertEquals("la build si ferma così, cosa devo fare?\n", Language.userWords(maven));
        assertEquals("Italian", Language.detect(Language.userWords(maven)));
        assertEquals("perché?\n", Language.userWords("perché?\nnpm ERR! code ERESOLVE\nnpm ERR! peer react@\"^17\""));
    }

    @Test
    void englishAfterItalianIsRecognised() {
        // Asked in the pilot after Italian turns: each stayed Italian.
        assertEquals("English", Language.detect("explain this error"));
        assertEquals("English", Language.detect("why build 263 failed?"));
        assertEquals("English", Language.detect("show build 263 of billing-service/dev"));
        assertEquals("English", Language.detect("tell me the reason"));
        assertEquals("English", Language.detect("yes go"));
        assertEquals("English", Language.detect("What went wrong with release-start?"));
        assertEquals("Italian", Language.detect("sì vai"));
        assertEquals("Italian", Language.detect("dimmi il motivo per cui è fallita"));
        assertEquals("Italian", Language.detect("vai a vedere il log"));
    }

    @Test
    void noGuessWithoutEvidence() {
        assertNull(Language.detect("ok"));
        assertNull(Language.detect("demo-fail #3"));
        assertNull(Language.detect("release-start #3"), "a job name is no word of a language");    }
}
