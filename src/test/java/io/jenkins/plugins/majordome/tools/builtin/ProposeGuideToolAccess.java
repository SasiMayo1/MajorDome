package io.jenkins.plugins.majordome.tools.builtin;

import io.jenkins.plugins.majordome.util.Json;

/** Calls propose_guide from tests in other packages. */
public final class ProposeGuideToolAccess {

    private ProposeGuideToolAccess() {}

    public static String preview(String args) throws Exception {
        return new ProposeGuideTool().preview(Json.parse(args));
    }

    public static String perform(String args) throws Exception {
        return new ProposeGuideTool().perform(Json.parse(args));
    }
}
