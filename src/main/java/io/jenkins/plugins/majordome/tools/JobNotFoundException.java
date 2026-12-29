package io.jenkins.plugins.majordome.tools;

import edu.umd.cs.findbugs.annotations.CheckForNull;

/**
 * A job name that matches no visible job. When exactly one visible job is an obvious match (same name
 * in another case, the same job name without or with a wrong folder, a one-letter typo), {@link
 * #getUniqueMatch} names it, so the caller can retry with it instead of relying on the model to do so.
 */
public class JobNotFoundException extends ToolException {

    private static final long serialVersionUID = 1L;

    private final String wanted;
    private final String uniqueMatch;
    private final Integer buildNumber;

    public JobNotFoundException(String message, String wanted, @CheckForNull String uniqueMatch) {
        this(message, wanted, uniqueMatch, null);
    }

    /** {@code buildNumber}: the name was a build path, "job/42", copied from a page URL. */
    public JobNotFoundException(String message, String wanted, @CheckForNull String uniqueMatch,
            @CheckForNull Integer buildNumber) {
        super(message);
        this.wanted = wanted;
        this.uniqueMatch = uniqueMatch;
        this.buildNumber = buildNumber;
    }

    @CheckForNull
    public Integer getBuildNumber() {
        return buildNumber;
    }

    /** The name as given, without leading or trailing slashes. */
    public String getWanted() {
        return wanted;
    }

    @CheckForNull
    public String getUniqueMatch() {
        return uniqueMatch;
    }
}
