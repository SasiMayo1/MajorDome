package io.jenkins.plugins.majordome.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class KnownFixesTest {

    @Test
    void dubiousOwnershipGivesTheSafeDirectoryOfThePath() {
        List<String> fixes = KnownFixes.forText(
                "stderr: fatal: detected dubious ownership in repository at '/w/shop_dev'\nTo add an exception", "Italian");
        assertEquals(1, fixes.size(), fixes.toString());
        assertTrue(fixes.get(0).contains("`git config --global --add safe.directory '/w/shop_dev'`"), fixes.get(0));
    }

    @Test
    void theSandboxIsApprovedByAnAdministrator() {
        String fix = KnownFixes.forText(
                "La pipeline si ferma con \"Scripts not permitted to use method groovy.json.JsonSlurper parseText\"",
                "Italian").get(0);
        assertTrue(fix.contains("approva") && fix.contains("In-process Script Approval"), fix);
        String en = KnownFixes.forText("scripts not permitted to use staticMethod x", "English").get(0);
        assertTrue(en.contains("approves"), en);
    }

    @Test
    void aClassFileVersionIsTheJavaVersion() {
        String fix = KnownFixes.forText("BUG! exception in phase 'semantic analysis' Unsupported class file major"
                + " version 65", "Italian").get(0);
        assertTrue(fix.startsWith("La versione di classe 65 è Java 21"), fix);
        assertTrue(KnownFixes.forText("Unsupported class file major version 61", null).get(0).contains("Java 17"));
        assertTrue(KnownFixes.forText("Unsupported class file major version 99", null).isEmpty());
    }

    @Test
    void anUntrustedCertificateGoesInTheTruststore() {
        String fix = KnownFixes.forText("Could not transfer artifact: PKIX path building failed:"
                + " sun.security.provider.certpath.SunCertPathBuilderException", "Italian").get(0);
        assertTrue(fix.contains("certificato") && fix.contains("keytool") && fix.contains("truststore"), fix);
    }

    @Test
    void aPeerDependencyConflictNamesBothPackages() {
        String fix = KnownFixes.forText("npm ci nella pipeline fallisce, perché?\nnpm ERR! code ERESOLVE\n"
                + "npm ERR! Found: react@18.2.0\nnpm ERR! node_modules/react\n"
                + "npm ERR! peer react@\"^17.0.0\" from old-widget@2.3.1", "Italian").get(0);
        assertEquals("`old-widget@2.3.1` richiede `react@^17.0.0` (peer dependency), ma il progetto usa `react@18.2.0`."
                + " Aggiorna `old-widget@2.3.1` a una versione che supporta `react@18.2.0`; come ripiego,"
                + " `npm ci --legacy-peer-deps` ignora il conflitto.", fix);
    }

    @Test
    void dockerAndPipErrors() {
        String docker = KnownFixes.forText("ERROR: permission denied while trying to connect to the Docker daemon"
                + " socket at unix:///var/run/docker.sock", "English").get(0);
        assertTrue(docker.contains("`docker` group") && docker.contains("usermod"), docker);
        String pip = KnownFixes.forText("error: externally-managed-environment", "English").get(0);
        assertTrue(pip.contains("virtual environment") && pip.contains("venv"), pip);
    }

    @Test
    void nothingForOrdinaryQuestions() {
        assertTrue(KnownFixes.forText("Perché la build di backend è fallita?", "Italian").isEmpty());
        assertTrue(KnownFixes.forText("How do I add a parameter to a Pipeline?", "English").isEmpty());
    }

    @Test
    void theOpeningNamesEveryFix() {
        assertEquals("🔎 **Known error**: a\n\n🔎 **Known error**: b", KnownFixes.text(List.of("a", "b"), "English"));
    }
}
