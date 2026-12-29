package io.jenkins.plugins.majordome.web;

import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.model.listeners.RunListener;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.DaemonThreadFactory;
import hudson.util.NamingThreadFactory;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.agent.ChatService;
import io.jenkins.plugins.majordome.agent.Suggestions;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.llm.LlmProvider;
import io.jenkins.plugins.majordome.tools.AgentTool;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.usage.UsageStore;
import io.jenkins.plugins.majordome.util.Json;
import java.time.LocalDate;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import jenkins.util.SystemProperties;

/**
 * Writes the explanation of a failed or unstable build in the background, when the administrator turned
 * it on: on a CPU the answer takes 30 to 90 seconds, and this way it is already on the build page when
 * someone looks. One at a time, only while no chat reply is being written, at most {@link #MAX_PER_DAY} a
 * day; builds that fail while {@link #MAX_WAITING} wait are skipped.
 *
 * <p>Runs as SYSTEM but reads only that build, through {@code diagnose_build} called by the code (the model
 * gets no tool to call): what it writes comes from what anyone who can see the build already sees.
 */
@Extension
public final class PreparedDiagnoses extends RunListener<Run<?, ?>> {

    private static final Logger LOGGER = Logger.getLogger(PreparedDiagnoses.class.getName());

    static final int MAX_PER_DAY = SystemProperties.getInteger(PreparedDiagnoses.class.getName() + ".maxPerDay", 20);
    static final int MAX_WAITING = 5;
    /** How long a waiting diagnosis lets chat replies go first before it is dropped. */
    static final long MAX_WAIT_MS = TimeUnit.MINUTES.toMillis(30);
    static final long IDLE_POLL_MS = SystemProperties.getLong(PreparedDiagnoses.class.getName() + ".idlePollMs", 10_000L);
    /** Who the usage and the audit log name for this work. */
    static final String ACTOR = "MajorDome (background)";

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(MAX_WAITING),
            new NamingThreadFactory(new DaemonThreadFactory(), "MajorDome prepared diagnosis"),
            new ThreadPoolExecutor.DiscardPolicy());

    private LocalDate day;
    private int today;

    public PreparedDiagnoses() {
        executor.allowCoreThreadTimeOut(true);
    }

    @Override
    public void onCompleted(Run<?, ?> run, TaskListener listener) {
        Result result = run.getResult();
        if (result != Result.FAILURE && result != Result.UNSTABLE) {
            return; // aborted on purpose, or not built: nothing to explain
        }
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        if (!config.isPrepareDiagnoses() || !config.isReady() || !takeOneOfToday()) {
            return;
        }
        String job = run.getParent().getFullName();
        int number = run.getNumber();
        executor.execute(() -> prepare(job, number));
    }

    private synchronized boolean takeOneOfToday() {
        LocalDate now = LocalDate.now();
        if (!now.equals(day)) {
            day = now;
            today = 0;
        }
        if (today >= MAX_PER_DAY) {
            return false;
        }
        today++;
        return true;
    }

    private void prepare(String jobName, int number) {
        try {
            long deadline = System.currentTimeMillis() + MAX_WAIT_MS;
            while (ChatTurns.get().isBusy()) {
                if (System.currentTimeMillis() > deadline) {
                    return; // people kept chatting: they come first
                }
                Thread.sleep(IDLE_POLL_MS);
            }
            MajorDomeConfiguration config = MajorDomeConfiguration.get();
            if (!config.isPrepareDiagnoses() || !config.isReady()) {
                return;
            }
            try (ACLContext ignored = ACL.as2(ACL.SYSTEM2)) {
                Job<?, ?> job = Jenkins.get().getItemByFullName(jobName, Job.class);
                Run<?, ?> run = job == null ? null : job.getBuildByNumber(number);
                ReadTool diagnose = AgentTool.all().stream()
                        .filter(t -> t instanceof ReadTool && "diagnose_build".equals(t.getName()))
                        .map(ReadTool.class::cast).findFirst().orElse(null);
                LlmProvider provider = config.getProvider();
                if (run == null || diagnose == null || provider == null) {
                    return;
                }
                String lang = "it".equals(Locale.getDefault().getLanguage()) ? "it" : "en";
                String question = Suggestions.forPage("/" + run.getUrl(), lang).get(0);
                ObjectNode args = Json.object().put("job", jobName).put("number", number);
                ChatService.Explanation answer = ChatService.explain(
                        provider, question, args,
                        io.jenkins.plugins.majordome.util.Injection.clean(diagnose.execute(args)));
                if (answer == null) {
                    return;
                }
                UsageStore.get().record(ACTOR, answer.inputTokens(), answer.outputTokens());
                run.addOrReplaceAction(new PreparedDiagnosis(answer.text(), question, System.currentTimeMillis()));
                run.save();
                AuditLog.get().append("diagnosis_prepared", ACTOR, Json.object()
                        .put("job", jobName).put("build", number)
                        .put("inputTokens", answer.inputTokens()).put("outputTokens", answer.outputTokens()));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOGGER.log(Level.FINE, "No prepared diagnosis for " + jobName + " #" + number, e);
        }
    }
}
