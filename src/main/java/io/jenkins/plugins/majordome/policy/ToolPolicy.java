package io.jenkins.plugins.majordome.policy;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.majordome.Messages;
import io.jenkins.plugins.majordome.tools.AgentTool;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.util.Locale;
import java.util.TreeMap;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * How an administrator wants one tool to be used. Tools without a policy are {@link Mode#ENABLED}:
 * read tools run, write tools are proposed and run when the user confirms.
 */
public class ToolPolicy extends AbstractDescribableImpl<ToolPolicy> {

    public enum Mode {
        /** The default: read tools run, changes need the user's confirmation. */
        ENABLED,
        /** Never offered to the model, for anyone. */
        DISABLED,
        /**
         * For write tools: after the user confirms, a second administrator must approve the change, and it
         * runs as that administrator. For read tools it means {@link #ENABLED}.
         */
        FOUR_EYES
    }

    private final String tool;
    private final Mode mode;

    @DataBoundConstructor
    public ToolPolicy(String tool, Mode mode) {
        this.tool = tool == null ? "" : tool.trim().toLowerCase(Locale.ROOT);
        this.mode = mode == null ? Mode.ENABLED : mode;
    }

    public String getTool() {
        return tool;
    }

    public Mode getMode() {
        return mode;
    }

    @Override
    public String toString() {
        return tool + "=" + mode;
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<ToolPolicy> {

        @NonNull
        @Override
        public String getDisplayName() {
            return Messages.ToolPolicy_DisplayName();
        }

        @POST
        public ListBoxModel doFillToolItems() {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            ListBoxModel items = new ListBoxModel();
            TreeMap<String, AgentTool> sorted = new TreeMap<>();
            for (AgentTool t : AgentTool.all()) {
                sorted.putIfAbsent(t.getName(), t);
            }
            for (AgentTool t : sorted.values()) {
                items.add(t.getName() + (t instanceof WriteTool ? " ✎" : ""), t.getName());
            }
            return items;
        }

        @POST
        public ListBoxModel doFillModeItems() {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            ListBoxModel items = new ListBoxModel();
            items.add(Messages.ToolPolicy_Mode_ENABLED(), Mode.ENABLED.name());
            items.add(Messages.ToolPolicy_Mode_DISABLED(), Mode.DISABLED.name());
            items.add(Messages.ToolPolicy_Mode_FOUR_EYES(), Mode.FOUR_EYES.name());
            return items;
        }

        @POST
        public FormValidation doCheckMode(@QueryParameter String tool, @QueryParameter String mode) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            if (Mode.FOUR_EYES.name().equals(mode)) {
                AgentTool found = ToolPolicies.find(tool);
                if (found != null && !(found instanceof WriteTool)) {
                    return FormValidation.warning(Messages.ToolPolicy_FourEyesOnReadTool());
                }
            }
            return FormValidation.ok();
        }
    }
}
