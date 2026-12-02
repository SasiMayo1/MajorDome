package io.jenkins.plugins.majordome.policy;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.tools.AgentTool;
import io.jenkins.plugins.majordome.tools.WriteTool;

/** Looks up the administrator's policy for a tool. */
public final class ToolPolicies {

    private ToolPolicies() {}

    /** The mode set for {@code toolName}; the last policy wins if a tool is listed twice. */
    public static ToolPolicy.Mode modeOf(String toolName) {
        ToolPolicy.Mode mode = ToolPolicy.Mode.ENABLED;
        for (ToolPolicy p : MajorDomeConfiguration.get().getToolPolicies()) {
            if (p.getTool().equals(toolName)) {
                mode = p.getMode();
            }
        }
        return mode;
    }

    public static boolean isDisabled(String toolName) {
        return modeOf(toolName) == ToolPolicy.Mode.DISABLED;
    }

    /** Whether changes made with {@code tool} need a second administrator's approval. */
    public static boolean needsSecondApproval(AgentTool tool) {
        return tool instanceof WriteTool && modeOf(tool.getName()) == ToolPolicy.Mode.FOUR_EYES;
    }

    @CheckForNull
    static AgentTool find(@CheckForNull String name) {
        if (name == null) {
            return null;
        }
        for (AgentTool t : AgentTool.all()) {
            if (t.getName().equals(name)) {
                return t;
            }
        }
        return null;
    }
}
