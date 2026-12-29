package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.node.ArrayNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.model.Run;
import java.util.SortedSet;

/**
 * The stages where a Pipeline build went wrong, for tools that must not depend on the Pipeline plugins
 * themselves ({@link DiagnoseBuildTool}). Implemented by {@link GetPipelineStagesTool}, which is only
 * loaded when Pipeline is installed: this interface mentions no Pipeline class, so callers can look it
 * up among the tools without linking against Pipeline.
 */
public interface FailedStages {

    /**
     * The innermost stages or parallel branches that failed, were aborted or are unstable, in execution
     * order; empty when every stage passed, {@code null} when the build is not a Pipeline or its graph is
     * not available.
     */
    @CheckForNull
    ArrayNode failedStages(Run<?, ?> run);

    /**
     * The agents the Pipeline ran its {@code node} blocks on ("built-in node" for the controller), or
     * {@code null} when the build is not a Pipeline or its graph is not available.
     */
    @CheckForNull
    SortedSet<String> agents(Run<?, ?> run);
}
