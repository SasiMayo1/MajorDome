package io.jenkins.plugins.majordome.web;

import java.util.Locale;
import org.jvnet.localizer.Localizable;
import org.kohsuke.stapler.Stapler;
import org.kohsuke.stapler.StaplerRequest2;

/**
 * The language of the chat interface: Italian for an Italian Jenkins locale, English otherwise. The
 * locale is the one Jenkins uses for the rest of the page (browser language, or the Locale plugin).
 * The model answers in the language the user writes in, whatever this says.
 */
final class UiLanguage {

    static final String ITALIAN = "it";
    static final String ENGLISH = "en";

    private UiLanguage() {}

    static String current() {
        return ITALIAN.equals(locale().getLanguage()) ? ITALIAN : ENGLISH;
    }

    /** The locale of the current request, or the JVM default outside a request. */
    static Locale locale() {
        StaplerRequest2 req = Stapler.getCurrentRequest2();
        Locale locale = req != null ? req.getLocale() : null;
        return locale != null ? locale : Locale.getDefault();
    }

    /** A message in the language of the current request, whatever locale provider Jenkins installed. */
    static String text(Localizable message) {
        return message.toString(locale());
    }
}
