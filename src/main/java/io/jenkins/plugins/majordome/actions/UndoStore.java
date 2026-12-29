package io.jenkins.plugins.majordome.actions;

import com.fasterxml.jackson.databind.JsonNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Changes that can be undone, by the id of the confirmed proposal that made them: the arguments that undo
 * them, for the same tool, and the state of what they touched right after the change. An undo is offered as a
 * new proposal, checked and confirmed like any other, and refused once that state is no longer the same:
 * someone changed it in the meantime. In memory, like {@link PendingActionStore}; an undo expires after
 * {@link #TTL}.
 */
@Extension
public class UndoStore {

    static final Duration TTL = Duration.ofHours(Long.getLong(UndoStore.class.getName() + ".ttlHours", 24));

    /** How to undo the change made by the proposal {@code actionId}. */
    public record Undo(String actionId, String userId, String toolName, JsonNode args, String state, Instant expiresAt) {
        public Undo {
            args = args.deepCopy();
        }

        @Override
        public JsonNode args() {
            return args.deepCopy();
        }
    }

    private final Map<String, Undo> undos = new ConcurrentHashMap<>();
    /** Proposals that undo a change, by their id: the undo they come from. */
    private final Map<String, Undo> undoing = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    public static UndoStore get() {
        return ExtensionList.lookupSingleton(UndoStore.class);
    }

    /** For tests. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    public void remember(String actionId, String userId, String toolName, JsonNode args, String state) {
        purgeExpired();
        undos.put(actionId, new Undo(actionId, userId, toolName, args, state, clock.instant().plus(TTL)));
    }

    /** Whether {@code userId} can still ask to undo the change made by {@code actionId}. */
    public boolean canUndo(String actionId, String userId) {
        Undo u = undos.get(actionId);
        return u != null && u.userId().equals(userId) && !clock.instant().isAfter(u.expiresAt());
    }

    /** The undo of {@code actionId}, for {@code userId} only. It stays until the undo itself runs. */
    public Undo find(String actionId, String userId) throws ActionException {
        Undo u = undos.get(actionId);
        if (u == null) {
            throw new ActionException(ActionException.Reason.NOT_FOUND, "This change cannot be undone, or was undone already");
        }
        if (!u.userId().equals(userId)) {
            throw new ActionException(ActionException.Reason.NOT_YOURS, "Only who made a change can undo it");
        }
        if (clock.instant().isAfter(u.expiresAt())) {
            undos.remove(actionId);
            throw new ActionException(ActionException.Reason.EXPIRED, "Too late to undo this change");
        }
        return u;
    }

    /** {@code proposalId} undoes {@code undo}: it runs only while the state is still {@code undo.state()}. */
    public void proposed(String proposalId, Undo undo) {
        undoing.put(proposalId, undo);
    }

    /** The undo that the proposal {@code proposalId} carries out, or null when it is an ordinary change. */
    @CheckForNull
    public Undo undoneBy(String proposalId) {
        return undoing.get(proposalId);
    }

    /** The proposal {@code proposalId} ran: the change it undid cannot be undone again. */
    public void done(String proposalId) {
        Undo u = undoing.remove(proposalId);
        if (u != null) {
            undos.remove(u.actionId());
        }
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        undos.values().removeIf(u -> now.isAfter(u.expiresAt()));
        undoing.values().removeIf(u -> now.isAfter(u.expiresAt()));
    }
}
