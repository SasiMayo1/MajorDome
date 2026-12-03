package io.jenkins.plugins.majordome.policy;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.tools.AgentTool;
import io.jenkins.plugins.majordome.tools.WriteTool;

/** Looks up the administrator's policy for a tool. */
public final class ToolPolicies {

    private ToolPolicies() {}

    /**
     * The mode set for {@code toolName}; the last policy wins if a tool is listed twice. A tool with no
     * policy is enabled, unless it is {@linkplain WriteTool#isOffByDefault() off by default}; in read-only mode
     * those are off whatever their policy.
     */
    public static ToolPolicy.Mode modeOf(String toolName) {
        ToolPolicy.Mode mode = explicitMode(toolName);
        AgentTool tool = mode == ToolPolicy.Mode.DISABLED ? null : find(toolName);
        if (tool instanceof WriteTool w && w.isOffByDefault()) {
            return mode == null || isReadOnly() ? ToolPolicy.Mode.DISABLED : mode;
        }
        return mode == null ? ToolPolicy.Mode.ENABLED : mode;
    }

    @CheckForNull
    private static ToolPolicy.Mode explicitMode(String toolName) {
        ToolPolicy.Mode mode = null;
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

    /** The tools that change something, without those {@linkplain WriteTool#isOffByDefault() off by default}. */
    public static java.util.List<String> writeTools() {
        return AgentTool.all().stream().filter(t -> t instanceof WriteTool w && !w.isOffByDefault())
                .map(AgentTool::getName).sorted().toList();
    }

    /** Whether no tool that changes something is offered: the assistant only reads and explains. */
    public static boolean isReadOnly() {
        java.util.List<String> writes = writeTools();
        return !writes.isEmpty() && writes.stream().allMatch(t -> explicitMode(t) == ToolPolicy.Mode.DISABLED);
    }

    /**
     * Sets every write tool to {@code mode} in one go, keeping the policies of read tools: "read only" for a
     * pilot ({@link ToolPolicy.Mode#DISABLED}), then four eyes, then enabled.
     */
    public static void setAllWriteTools(ToolPolicy.Mode mode) {
        java.util.Set<String> writes = new java.util.HashSet<>(writeTools());
        java.util.List<ToolPolicy> policies = new java.util.ArrayList<>();
        for (ToolPolicy p : MajorDomeConfiguration.get().getToolPolicies()) {
            if (!writes.contains(p.getTool())) {
                policies.add(p);
            }
        }
        if (mode != ToolPolicy.Mode.ENABLED) {
            writes.stream().sorted().forEach(t -> policies.add(new ToolPolicy(t, mode)));
        }
        MajorDomeConfiguration.get().setToolPolicies(policies);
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
