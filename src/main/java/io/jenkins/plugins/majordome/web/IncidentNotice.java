package io.jenkins.plugins.majordome.web;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Action;
import hudson.model.Result;
import hudson.model.Run;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.memory.FailureMemory;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import jenkins.model.TransientActionFactory;

/**
 * On a failed build that is part of an incident (the same error in several jobs within minutes), a notice
 * at the top of its page: look at the shared service before reading this job's commits. Only the jobs the
 * user may read are counted and named. Computed without the model.
 */
@Extension
@SuppressWarnings("rawtypes")
public final class IncidentNotice extends TransientActionFactory<Run> {

    @Override
    public Class<Run> type() {
        return Run.class;
    }

    @NonNull
    @Override
    public Collection<? extends Action> createFor(@NonNull Run run) {
        Result result = run.getResult();
        MajorDomeConfiguration c = MajorDomeConfiguration.get();
        if (run.isBuilding() || result == null || !result.isWorseThan(Result.SUCCESS) || c.getIncidentJobs() <= 0) {
            return List.of();
        }
        FailureMemory.Incident i = FailureMemory.get().incidentOf(run.getParent().getFullName(), run.getNumber(),
                c.getIncidentJobs(), TimeUnit.MINUTES.toMillis(c.getIncidentMinutes()), FailureMemory::canRead);
        return i == null ? List.of() : List.of(new Notice(i));
    }

    /** No link and no side-panel entry: only {@code summary.jelly}, on the build's page. */
    public record Notice(FailureMemory.Incident incident) implements Action {

        public String getJobs() {
            return incident.getJobs();
        }

        public int getCount() {
            return incident.jobs().size();
        }

        public long getMinutes() {
            return Math.max(1, incident.getMinutes());
        }

        @Override
        public String getIconFileName() {
            return null;
        }

        @Override
        public String getDisplayName() {
            return null;
        }

        @Override
        public String getUrlName() {
            return null;
        }
    }
}
