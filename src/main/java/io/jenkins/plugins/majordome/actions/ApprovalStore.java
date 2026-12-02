package io.jenkins.plugins.majordome.actions;

import hudson.Extension;
import hudson.ExtensionList;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Changes the user confirmed that wait for a second administrator ("four eyes"). In memory, like
 * {@link PendingActionStore}: after a restart the user asks again. A request expires after {@link #TTL}.
 */
@Extension
public class ApprovalStore {

    /** How long a confirmed change waits for a second administrator. */
    static final Duration TTL = Duration.ofHours(
            Long.getLong(ApprovalStore.class.getName() + ".ttlHours", 24));

    /** A confirmed proposal waiting for approval. Its id is the proposal's. */
    public record Request(PendingAction action, Instant requestedAt, Instant expiresAt) {
        public String id() {
            return action.id();
        }

        public String requester() {
            return action.userId();
        }
    }

    private final Map<String, Request> requests = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    public static ApprovalStore get() {
        return ExtensionList.lookupSingleton(ApprovalStore.class);
    }

    /** For tests. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    public Request request(PendingAction action) {
        purgeExpired();
        Instant now = clock.instant();
        Request request = new Request(action, now, now.plus(TTL));
        requests.put(action.id(), request);
        return request;
    }

    /** Waiting requests, oldest first. */
    public List<Request> waiting() {
        purgeExpired();
        return requests.values().stream()
                .sorted((a, b) -> a.requestedAt().compareTo(b.requestedAt()))
                .toList();
    }

    /**
     * Removes and returns the request so that {@code approverId} can decide it. Whoever asked for a change
     * cannot approve it: that request stays for another administrator.
     */
    public Request take(String id, String approverId) throws ActionException {
        Request request = requests.get(id);
        if (request == null) {
            throw new ActionException(ActionException.Reason.NOT_FOUND, "Unknown or already decided request");
        }
        if (request.requester().equals(approverId)) {
            throw new ActionException(ActionException.Reason.NOT_YOURS,
                    "A change must be approved by an administrator other than the one who asked for it");
        }
        if (!requests.remove(id, request)) {
            throw new ActionException(ActionException.Reason.NOT_FOUND, "Request already decided");
        }
        if (clock.instant().isAfter(request.expiresAt())) {
            throw new ActionException(ActionException.Reason.EXPIRED, "This request has expired");
        }
        return request;
    }

    /** Whether request {@code id} still waits (not decided, not expired, no restart since). */
    public boolean isWaiting(String id) {
        Request request = requests.get(id);
        return request != null && !clock.instant().isAfter(request.expiresAt());
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        requests.values().removeIf(r -> now.isAfter(r.expiresAt()));
    }
}
