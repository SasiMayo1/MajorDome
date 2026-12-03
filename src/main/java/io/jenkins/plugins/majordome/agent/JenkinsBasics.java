package io.jenkins.plugins.majordome.agent;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * The short sheet of Jenkins basics that is always in the system prompt: architecture, the Declarative
 * skeleton and its rules, Groovy quoting, credentials, build results and the classic errors. Small models
 * get these wrong from memory, and they are needed by too many questions to rely on the search finding them.
 */
final class JenkinsBasics {

    static final String RESOURCE = "/io/jenkins/plugins/majordome/knowledge/jenkins-basics.md";

    /** The sheet. Fails the class loading if the resource is missing: a broken build, not a runtime case. */
    static final String TEXT = load();

    private JenkinsBasics() {}

    private static String load() {
        try (InputStream in = JenkinsBasics.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + RESOURCE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
