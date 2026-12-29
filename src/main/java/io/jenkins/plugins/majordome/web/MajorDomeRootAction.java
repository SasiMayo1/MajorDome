package io.jenkins.plugins.majordome.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.Util;
import hudson.model.RootAction;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.Messages;
import io.jenkins.plugins.majordome.actions.ActionException;
import io.jenkins.plugins.majordome.actions.ApprovalStore;
import io.jenkins.plugins.majordome.agent.ChatService;
import io.jenkins.plugins.majordome.agent.Conversation;
import io.jenkins.plugins.majordome.agent.ConversationStore;
import io.jenkins.plugins.majordome.agent.Suggestions;
import io.jenkins.plugins.majordome.agent.TranscriptEntry;
import io.jenkins.plugins.majordome.llm.LlmException;
import io.jenkins.plugins.majordome.usage.UsageStore;
import io.jenkins.plugins.majordome.util.Json;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerProxy;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.verb.GET;
import org.kohsuke.stapler.verb.POST;

/**
 * {@code /majordome}: the full-page chat and the JSON endpoints used by the chat widget. Every request
 * requires MajorDome/Use; POST requests are also protected by the Jenkins CSRF crumb.
 */
@Extension
public class MajorDomeRootAction implements RootAction, StaplerProxy {

    @Override
    public String getIconFileName() {
        return Jenkins.get().hasPermission(MajorDomePermissions.USE) && MajorDomeConfiguration.get().isReady()
                ? "symbol-chatbubbles-outline plugin-ionicons-api"
                : null;
    }

    @Override
    public String getDisplayName() {
        return Messages.MajorDome_DisplayName();
    }

    @Override
    public String getUrlName() {
        return "majordome";
    }

    @Override
    public Object getTarget() {
        Jenkins.get().checkPermission(MajorDomePermissions.USE);
        return this;
    }

    private static Conversation conversation() {
        return ConversationStore.get().forUser(Jenkins.getAuthentication2().getName());
    }

    /**
     * Runs one turn and answers with its outcome as JSON ({@code reply}, {@code proposals},
     * {@code usage}). The turn runs in the background ({@link ChatTurns}); this request only waits for
     * it, without holding a Jenkins request thread when the servlet container supports async requests.
     */
    @POST
    public void doChat(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        ChatTurn turn = startTurn(req, rsp);
        if (turn != null) {
            attach(req, turn, -1, new JsonSink(rsp));
        }
    }

    /**
     * Same turn as {@link #doChat}, streamed as Server-Sent Events over the POST response: {@code turn}
     * ({@code id}), maybe {@code status} ({@code state: queued}), {@code text} ({@code delta}),
     * {@code tool} ({@code name}), {@code proposal}, then exactly one of {@code done} (the same JSON as
     * {@code /chat}) or {@code error}. Every event has an SSE {@code id}, its index, so a page can
     * attach again with {@link #doTurnEvents}. Errors found before the turn starts (empty message, not
     * configured, a turn already running) are plain JSON with an HTTP error status, like {@code /chat}.
     */
    @POST
    public void doChatStream(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        ChatTurn turn = startTurn(req, rsp);
        if (turn != null) {
            attach(req, turn, -1, new SseSink(rsp));
        }
    }

    /**
     * The events of the user's turn {@code id} after index {@code after}, then the next ones live, as
     * in {@link #doChatStream}. For a page that was reloaded while a reply was being written.
     */
    @GET
    public void doTurnEvents(StaplerRequest2 req, StaplerResponse2 rsp, @QueryParameter String id, @QueryParameter String after)
            throws IOException {
        ChatTurn turn = ChatTurns.get().find(Jenkins.getAuthentication2().getName(), Util.fixEmptyAndTrim(id));
        if (turn == null || Util.fixEmptyAndTrim(id) == null) {
            error(rsp, HttpServletResponse.SC_NOT_FOUND, "This reply is no longer available.");
            return;
        }
        int from;
        try {
            from = after == null || after.isBlank() ? -1 : Integer.parseInt(after.trim());
        } catch (NumberFormatException e) {
            from = -1;
        }
        attach(req, turn, from, new SseSink(rsp));
    }

    /** Stops the user's running turn, if any. */
    @POST
    public void doCancel(StaplerResponse2 rsp) throws IOException {
        ChatTurns.get().cancel(Jenkins.getAuthentication2().getName());
        write(rsp, HttpServletResponse.SC_OK, Json.object().put("status", "OK"));
    }

    /** Validates the request and starts the turn, or answers with an error and returns null. */
    @CheckForNull
    private static ChatTurn startTurn(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JsonNode body = readBody(req);
        String message = body.path("message").asText("");
        if (message.isBlank()) {
            error(rsp, HttpServletResponse.SC_BAD_REQUEST, UiLanguage.text(Messages._MajorDome_EmptyMessage()));
            return null;
        }
        String page = body.path("page").asText(null);
        Long remaining = UsageStore.get().remaining(Jenkins.getAuthentication2().getName());
        if (remaining != null && remaining <= 0) {
            error(rsp, HTTP_TOO_MANY_REQUESTS, UiLanguage.text(Messages._MajorDome_BudgetExhausted(
                    MajorDomeConfiguration.get().budgetFor(Jenkins.getAuthentication2().getName()),
                    UsageStore.currentMonth().plusMonths(1).atDay(1).toString())));
            return null;
        }
        try {
            return ChatTurns.get().start(
                    Jenkins.getAuthentication2(), ChatService.fromConfiguration(), conversation(), message, page);
        } catch (LlmException e) {
            error(rsp, HttpServletResponse.SC_BAD_GATEWAY, ProviderErrors.explain(e, UiLanguage.locale(),
                    Jenkins.get().hasPermission(Jenkins.ADMINISTER)));
        } catch (ChatTurns.BusyException e) {
            error(rsp, HttpServletResponse.SC_CONFLICT, e.getMessage());
        }
        return null;
    }

    /**
     * Sends the turn's events to {@code sink}. With async support the request thread is released at
     * once and the turn's thread writes the response; otherwise this thread waits for the end.
     */
    private static void attach(StaplerRequest2 req, ChatTurn turn, int after, BaseSink sink) throws IOException {
        sink.begin();
        if (!req.isAsyncSupported()) {
            turn.subscribe(after, sink);
            sink.await();
            return;
        }
        AsyncContext async = req.startAsync();
        async.setTimeout(0); // the turn decides when the response ends; pings keep the connection alive
        sink.onClose(() -> {
            try {
                async.complete();
            } catch (IllegalStateException e) {
                // already completed (the browser went away)
            }
        });
        async.addListener(new AsyncListener() {
            @Override
            public void onComplete(AsyncEvent event) {
                turn.unsubscribe(sink);
            }

            @Override
            public void onTimeout(AsyncEvent event) {
                turn.unsubscribe(sink);
                sink.close();
            }

            @Override
            public void onError(AsyncEvent event) {
                turn.unsubscribe(sink);
                sink.close();
            }

            @Override
            public void onStartAsync(AsyncEvent event) {}
        });
        turn.subscribe(after, sink);
    }

    /** A response that receives turn events. */
    private abstract static class BaseSink implements ChatTurn.Sink {
        private final AtomicBoolean closed = new AtomicBoolean();
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile Runnable onClose;

        /** Sets status and headers, before anything is written. */
        abstract void begin() throws IOException;

        void onClose(Runnable action) {
            onClose = action;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                done.countDown();
                Runnable action = onClose;
                if (action != null) {
                    action.run();
                }
            }
        }

        void await() {
            try {
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Server-Sent Events. A failed write means the browser went away: the turn goes on without it. */
    private static final class SseSink extends BaseSink {
        private final StaplerResponse2 rsp;
        private PrintWriter out;

        SseSink(StaplerResponse2 rsp) {
            this.rsp = rsp;
        }

        @Override
        void begin() throws IOException {
            rsp.setStatus(HttpServletResponse.SC_OK);
            rsp.setContentType("text/event-stream;charset=UTF-8");
            rsp.setHeader("Cache-Control", "no-store");
            rsp.setHeader("X-Accel-Buffering", "no"); // nginx: do not buffer the stream
            out = rsp.getWriter();
        }

        @Override
        public void send(ChatTurn.Event event) throws IOException {
            // Json.write emits one line (newlines inside strings are escaped), as SSE data requires.
            write("id: " + event.index() + "\nevent: " + event.name() + "\ndata: " + Json.write(event.data()) + "\n\n");
        }

        @Override
        public void ping() throws IOException {
            write(": ping\n\n");
        }

        private void write(String s) throws IOException {
            out.write(s);
            out.flush();
            if (out.checkError()) {
                throw new IOException("The browser closed the stream");
            }
        }
    }

    /** The outcome only, as the JSON of {@code /chat}. */
    private static final class JsonSink extends BaseSink {
        private final StaplerResponse2 rsp;

        JsonSink(StaplerResponse2 rsp) {
            this.rsp = rsp;
        }

        @Override
        void begin() {}

        @Override
        public void send(ChatTurn.Event event) throws IOException {
            if (event.name().equals("done")) {
                write(rsp, HttpServletResponse.SC_OK, event.data());
            } else if (event.name().equals("error")) {
                write(rsp, HttpServletResponse.SC_BAD_GATEWAY, event.data());
            }
        }

        @Override
        public void ping() {}
    }

    @POST
    public void doConfirm(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        String id = readBody(req).path("id").asText("");
        try {
            ChatService.Decision decision = ChatService.confirm(conversation(), id);
            ObjectNode out = Json.object();
            out.put("status", decision.status().name());
            out.put("message", decision.message());
            if (decision.executed()
                    && io.jenkins.plugins.majordome.actions.UndoStore.get().canUndo(id, Jenkins.getAuthentication2().getName())) {
                out.put("undoable", true);
            }
            write(rsp, HttpServletResponse.SC_OK, out);
        } catch (ActionException e) {
            error(rsp, statusFor(e), e.getMessage());
        }
    }

    /** "Undo" under a change the user made: a new proposal that undoes it, shown for confirmation. */
    @POST
    public void doUndo(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        String id = readBody(req).path("id").asText("");
        try {
            var action = ChatService.proposeUndo(conversation(), id);
            write(rsp, HttpServletResponse.SC_OK, Json.object().put("id", action.id()).put("tool", action.toolName())
                    .put("text", action.preview()).put("status", "PENDING"));
        } catch (ActionException e) {
            error(rsp, statusFor(e), e.getMessage());
        }
    }

    @POST
    public void doReject(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        String id = readBody(req).path("id").asText("");
        try {
            ChatService.reject(conversation(), id);
            write(rsp, HttpServletResponse.SC_OK, Json.object().put("status", "REJECTED"));
        } catch (ActionException e) {
            error(rsp, statusFor(e), e.getMessage());
        }
    }

    /**
     * "Wrong answer": keeps the reply ({@code ordinal}, counting the replies of this conversation from 0) and
     * what led to it, with the user's note, for the administrators and the benchmark.
     */
    @POST
    public void doFeedback(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JsonNode body = readBody(req);
        String userId = Jenkins.getAuthentication2().getName();
        try {
            var conv = conversation();
            var provider = MajorDomeConfiguration.get().getProvider();
            String id;
            synchronized (conv) {
                id = io.jenkins.plugins.majordome.feedback.FeedbackStore.get().add(userId, conv.getTranscript(),
                        body.path("ordinal").asInt(-1), body.path("note").asText(""),
                        provider == null ? "" : provider.fingerprint());
            }
            io.jenkins.plugins.majordome.audit.AuditLog.get().append("feedback", userId, Json.object().put("id", id));
            write(rsp, HttpServletResponse.SC_OK, Json.object().put("status", "OK").put("id", id));
        } catch (IllegalArgumentException e) {
            error(rsp, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        }
    }

    @POST
    public void doReset(StaplerResponse2 rsp) throws IOException {
        String userId = Jenkins.getAuthentication2().getName();
        ChatTurns.get().cancel(userId); // the reset waits for the turn to let go of the conversation
        ConversationStore.get().reset(userId);
        io.jenkins.plugins.majordome.actions.PendingActionStore.get().discardAllFor(userId);
        write(rsp, HttpServletResponse.SC_OK, Json.object().put("status", "OK"));
    }

    static final int HTTP_TOO_MANY_REQUESTS = 429;

    /**
     * Tokens used this month by the current user, the budget, and the estimated cost when prices are
     * configured. Administrators also get every user's usage ({@code users}), for this month or for
     * {@code month=YYYY-MM}.
     */
    @GET
    public void doUsage(StaplerResponse2 rsp, @QueryParameter String month) throws IOException {
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        YearMonth current = UsageStore.currentMonth();
        YearMonth wanted = current;
        if (Util.fixEmptyAndTrim(month) != null) {
            try {
                wanted = YearMonth.parse(month.trim());
            } catch (DateTimeParseException e) {
                error(rsp, HttpServletResponse.SC_BAD_REQUEST, "month must look like 2026-12");
                return;
            }
        }
        String userId = Jenkins.getAuthentication2().getName();
        UsageStore store = UsageStore.get();
        ObjectNode out = Json.object();
        out.put("month", wanted.toString());
        out.setAll(usageJson(store.of(userId, wanted), config));
        out.put("budget", config.budgetFor(userId));
        if (wanted.equals(current)) {
            Long remaining = store.remaining(userId);
            if (remaining != null) {
                out.put("remaining", remaining);
            }
        }
        if (Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
            ArrayNode users = out.putArray("users");
            for (UsageStore.Usage u : store.all(wanted)) {
                users.add(Json.object().put("user", u.userId()).setAll(usageJson(u, config)));
            }
        }
        write(rsp, HttpServletResponse.SC_OK, out);
    }

    private static ObjectNode usageJson(UsageStore.Usage u, MajorDomeConfiguration config) {
        ObjectNode o = Json.object();
        o.put("inputTokens", u.inputTokens());
        o.put("outputTokens", u.outputTokens());
        o.put("tokens", u.totalTokens());
        o.put("requests", u.requests());
        Double cost = u.cost(config);
        if (cost != null) {
            o.put("cost", Math.round(cost * 100) / 100d);
        }
        return o;
    }

    /** The page {@code /majordome/health}: how the jobs the user can see are doing. */
    public JobHealth getHealth() {
        return JobHealth.compute();
    }

    /** "it" or "en": the language of the chat interface, from the user's Jenkins locale. */
    public String getLanguage() {
        return UiLanguage.current();
    }

    /**
     * The transcript, so the floating widget survives page navigation. Read-only. An empty conversation
     * also gets a few questions to start from, chosen by the page ({@code page}, the path it is on).
     */
    @GET
    public void doHistory(@QueryParameter String page, StaplerResponse2 rsp) throws IOException {
        ObjectNode out = Json.object();
        boolean ready = MajorDomeConfiguration.get().isReady();
        out.put("ready", ready);
        if (ready && conversation().getTranscript().isEmpty()) {
            ArrayNode suggestions = out.putArray("suggestions");
            Suggestions.forPage(page, UiLanguage.current()).forEach(suggestions::add);
        }
        ChatTurn running = ChatTurns.get().find(Jenkins.getAuthentication2().getName(), null);
        if (running != null) {
            out.put("turn", running.getId()); // a reply is being written: the page can attach to it
        }
        ArrayNode entries = out.putArray("entries");
        for (TranscriptEntry e : conversation().getTranscript()) {
            ObjectNode o = entries.addObject();
            o.put("kind", e.getKind().name());
            o.put("text", e.getText());
            if (e.getActionId() != null) {
                o.put("id", e.getActionId());
                o.put("tool", e.getToolName());
                TranscriptEntry.Status status = e.getStatus();
                String result = e.getResult();
                if (status == TranscriptEntry.Status.AWAITING_APPROVAL && !ApprovalStore.get().isWaiting(e.getActionId())) {
                    status = TranscriptEntry.Status.EXPIRED; // nobody approved it in time
                    result = null;
                }
                o.put("status", status == null ? null : status.name());
                o.put("result", result);
                if (status == TranscriptEntry.Status.EXECUTED
                        && io.jenkins.plugins.majordome.actions.UndoStore.get().canUndo(e.getActionId(), Jenkins.getAuthentication2().getName())) {
                    o.put("undoable", true);
                }
            }
        }
        write(rsp, HttpServletResponse.SC_OK, out);
    }

    private static int statusFor(ActionException e) {
        return switch (e.getReason()) {
            case NOT_FOUND -> HttpServletResponse.SC_NOT_FOUND;
            case EXPIRED -> HttpServletResponse.SC_GONE;
            case NOT_YOURS -> HttpServletResponse.SC_FORBIDDEN;
            case CONFLICT -> HttpServletResponse.SC_CONFLICT;
        };
    }

    private static JsonNode readBody(StaplerRequest2 req) throws IOException {
        try {
            JsonNode node = Json.MAPPER.readTree(req.getInputStream());
            return node == null ? Json.object() : node;
        } catch (IOException e) {
            return Json.object();
        }
    }

    private static void write(StaplerResponse2 rsp, int status, JsonNode body) throws IOException {
        rsp.setStatus(status);
        rsp.setContentType("application/json;charset=UTF-8");
        rsp.setHeader("Cache-Control", "no-store");
        rsp.getWriter().write(Json.write(body));
    }

    private static void error(StaplerResponse2 rsp, int status, String message) throws IOException {
        write(rsp, status, Json.object().put("error", message));
    }
}
