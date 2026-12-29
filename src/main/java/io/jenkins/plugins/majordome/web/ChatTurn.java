package io.jenkins.plugins.majordome.web;

import com.fasterxml.jackson.databind.JsonNode;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * One chat turn running in the background, as an ordered log of events ({@code turn}, {@code status},
 * {@code text}, {@code tool}, {@code proposal}, then exactly one of {@code done} or {@code error}).
 *
 * <p>Browsers subscribe to it and get the events they missed, then the new ones as they happen. So a
 * page that is reloaded or left in the middle of a turn can attach again; the turn itself never
 * depends on a browser being connected.
 */
final class ChatTurn {

    private static final Logger LOGGER = Logger.getLogger(ChatTurn.class.getName());

    /** Text pieces beyond this are not kept for late subscribers: the final {@code done} has the whole reply. */
    static final int MAX_EVENTS = 20_000;

    record Event(int index, String name, JsonNode data) {
        boolean isFinal() {
            return name.equals("done") || name.equals("error");
        }
    }

    /** Where events go. Called with the turn locked: implementations write and return. */
    interface Sink {
        void send(Event event) throws IOException;

        /** Keeps idle connections (and proxies) from timing out while the model is thinking. */
        void ping() throws IOException;

        /** No more events will come: the turn finished, or this sink failed or was dropped. */
        void close();
    }

    private final String id;
    private final String userId;
    private final List<Event> events = new ArrayList<>();
    private final List<Sink> sinks = new ArrayList<>();
    private boolean finished;
    private int dropped;
    private volatile Future<?> future;

    ChatTurn(String id, String userId) {
        this.id = id;
        this.userId = userId;
    }

    String getId() {
        return id;
    }

    String getUserId() {
        return userId;
    }

    void setFuture(Future<?> future) {
        this.future = future;
    }

    synchronized boolean isFinished() {
        return finished;
    }

    /** Appends an event and delivers it. Ignored once the turn finished (e.g. after a cancel). */
    synchronized void emit(String name, JsonNode data) {
        if (finished) {
            return;
        }
        boolean isFinal = name.equals("done") || name.equals("error");
        if (!isFinal && events.size() >= MAX_EVENTS) {
            dropped++;
            return;
        }
        Event event = new Event(events.size() + dropped, name, data);
        events.add(event);
        // Copies: closing a sink completes its response, whose listener unsubscribes it from this list.
        for (Sink sink : List.copyOf(sinks)) {
            try {
                sink.send(event);
            } catch (IOException | RuntimeException e) {
                LOGGER.log(Level.FINE, "MajorDome: a chat stream went away", e);
                drop(sink);
            }
        }
        if (isFinal) {
            finished = true;
            List<Sink> open = List.copyOf(sinks);
            sinks.clear();
            open.forEach(Sink::close);
        }
    }

    private void drop(Sink sink) {
        sinks.remove(sink);
        sink.close();
    }

    /**
     * Sends the events after {@code after} (-1 for all), then keeps the sink for the next ones. On a
     * finished turn the sink is closed right after the replay.
     */
    synchronized void subscribe(int after, Sink sink) {
        try {
            for (Event event : events) {
                if (event.index() > after) {
                    sink.send(event);
                }
            }
        } catch (IOException | RuntimeException e) {
            sink.close();
            return;
        }
        if (finished) {
            sink.close();
        } else {
            sinks.add(sink);
        }
    }

    synchronized void unsubscribe(Sink sink) {
        sinks.remove(sink);
    }

    synchronized void ping() {
        for (Sink sink : List.copyOf(sinks)) {
            try {
                sink.ping();
            } catch (IOException | RuntimeException e) {
                drop(sink);
            }
        }
    }

    /** Stops the turn: interrupts the model call and ends the event log with an error. */
    void cancel() {
        Future<?> f = future;
        if (f != null) {
            f.cancel(true);
        }
        emit("error", Json.object().put("error", "Stopped."));
    }
}
