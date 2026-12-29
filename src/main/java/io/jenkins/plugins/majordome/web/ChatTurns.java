package io.jenkins.plugins.majordome.web;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.DaemonThreadFactory;
import hudson.util.NamingThreadFactory;
import io.jenkins.plugins.majordome.Messages;
import io.jenkins.plugins.majordome.actions.PendingAction;
import io.jenkins.plugins.majordome.agent.ChatService;
import io.jenkins.plugins.majordome.agent.Conversation;
import io.jenkins.plugins.majordome.agent.TurnListener;
import io.jenkins.plugins.majordome.agent.TurnResult;
import io.jenkins.plugins.majordome.llm.LlmException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import jenkins.util.SystemProperties;
import jenkins.util.Timer;
import org.springframework.security.core.Authentication;

/**
 * Runs chat turns on a small pool of background threads instead of the HTTP request threads of
 * Jenkins, which a turn on a slow (CPU-only) model would hold for a minute or more. Each user has at
 * most one running turn; the last one is kept so a reloaded page can attach to it again.
 */
@Extension
public class ChatTurns {

    private static final Logger LOGGER = Logger.getLogger(ChatTurns.class.getName());

    /** Turns that run at the same time; more wait in a queue. */
    static final int MAX_RUNNING = SystemProperties.getInteger(ChatTurns.class.getName() + ".maxRunning", 4);
    /** Turns that may wait for a free thread before new ones are refused. */
    static final int MAX_QUEUED = SystemProperties.getInteger(ChatTurns.class.getName() + ".maxQueued", 50);
    /** Seconds between keep-alive comments on open streams. */
    static final long PING_SECONDS = 15;

    private final ThreadPoolExecutor executor;
    private final Map<String, ChatTurn> latestByUser = new ConcurrentHashMap<>();

    public ChatTurns() {
        executor = new ThreadPoolExecutor(
                Math.max(1, MAX_RUNNING), Math.max(1, MAX_RUNNING), 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(Math.max(1, MAX_QUEUED)),
                new NamingThreadFactory(new DaemonThreadFactory(), "MajorDome chat turn"));
        executor.allowCoreThreadTimeOut(true);
        Timer.get().scheduleWithFixedDelay(this::ping, PING_SECONDS, PING_SECONDS, TimeUnit.SECONDS);
    }

    public static ChatTurns get() {
        return ExtensionList.lookupSingleton(ChatTurns.class);
    }

    /** Whether a reply is being written or waits for a thread: background work then waits its turn. */
    public boolean isBusy() {
        return executor.getActiveCount() > 0 || !executor.getQueue().isEmpty();
    }

    /** The user already has a turn running. */
    static final class BusyException extends Exception {
        BusyException(String message) {
            super(message);
        }
    }

    /**
     * Starts a turn for the user, running {@code service.chat} as {@code auth}. The first event is
     * {@code turn} with the turn id, so a browser can attach again later.
     */
    ChatTurn start(Authentication auth, ChatService service, Conversation conv, String message, @CheckForNull String page)
            throws BusyException {
        String userId = auth.getName();
        ChatTurn turn = new ChatTurn(UUID.randomUUID().toString(), userId);
        synchronized (this) {
            ChatTurn current = latestByUser.get(userId);
            if (current != null && !current.isFinished()) {
                throw new BusyException(UiLanguage.text(Messages._MajorDome_Busy()));
            }
            turn.emit("turn", Json.object().put("id", turn.getId()));
            if (executor.getActiveCount() >= executor.getMaximumPoolSize()) {
                turn.emit("status", Json.object().put("state", "queued"));
            }
            try {
                java.util.Locale locale = UiLanguage.locale(); // the request is gone when an error comes
                turn.setFuture(executor.submit(() -> run(turn, auth, service, conv, message, page, locale)));
            } catch (RejectedExecutionException e) {
                throw new BusyException(UiLanguage.text(Messages._MajorDome_Overloaded()));
            }
            latestByUser.put(userId, turn);
        }
        return turn;
    }

    private static void run(ChatTurn turn, Authentication auth, ChatService service, Conversation conv, String message, String page,
            java.util.Locale locale) {
        try (ACLContext ignored = ACL.as2(auth)) {
            TurnResult result = service.chat(conv, message, page, new TurnListener() {
                @Override
                public void onText(String delta) {
                    turn.emit("text", Json.object().put("delta", delta));
                }

                @Override
                public void onRetract() {
                    turn.emit("retract", Json.object());
                }

                @Override
                public void onToolStarted(String toolName) {
                    turn.emit("tool", Json.object().put("name", toolName));
                }

                @Override
                public void onProposal(PendingAction proposal) {
                    turn.emit("proposal", proposalJson(proposal));
                }
            });
            turn.emit("done", turnJson(result));
        } catch (LlmException e) {
            LOGGER.log(Level.FINE, "MajorDome model call failed", e);
            turn.emit("error", Json.object().put("error", ProviderErrors.explain(e, locale,
                    Jenkins.get().getACL().hasPermission2(auth, Jenkins.ADMINISTER))));
        } catch (InterruptedException e) {
            turn.emit("error", Json.object().put("error", "Stopped."));
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "MajorDome chat turn failed", e);
            turn.emit("error", Json.object().put("error", "Unexpected error"));
        } finally {
            // Whatever happened, the log ends (no-op if it already did).
            turn.emit("error", Json.object().put("error", "The turn ended without a reply."));
        }
    }

    /** The user's running turn, or their last one if it has this id. */
    @CheckForNull
    ChatTurn find(String userId, @CheckForNull String turnId) {
        ChatTurn turn = latestByUser.get(userId);
        if (turn == null) {
            return null;
        }
        return turnId == null ? (turn.isFinished() ? null : turn) : (turn.getId().equals(turnId) ? turn : null);
    }

    /** Stops the user's running turn, if any. */
    void cancel(String userId) {
        ChatTurn turn = find(userId, null);
        if (turn != null) {
            turn.cancel();
        }
    }

    private void ping() {
        for (ChatTurn turn : latestByUser.values()) {
            if (!turn.isFinished()) {
                turn.ping();
            }
        }
    }

    static ObjectNode turnJson(TurnResult turn) {
        ObjectNode out = Json.object();
        out.put("reply", turn.reply());
        ArrayNode proposals = out.putArray("proposals");
        for (PendingAction p : turn.proposals()) {
            proposals.add(proposalJson(p));
        }
        out.putObject("usage").put("inputTokens", turn.inputTokens()).put("outputTokens", turn.outputTokens());
        return out;
    }

    static ObjectNode proposalJson(PendingAction p) {
        return Json.object()
                .put("id", p.id())
                .put("tool", p.toolName())
                .put("preview", p.preview())
                .put("expiresAt", p.expiresAt().toString());
    }
}
