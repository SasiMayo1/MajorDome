package io.jenkins.plugins.majordome.agent;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.util.AtomicFileWriter;
import io.jenkins.plugins.majordome.util.Json;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * Conversations by user id. The transcript of each one is saved in {@code
 * $JENKINS_HOME/majordome/conversations/}, one JSON file per user named after a hash of the user id (ids
 * may contain any character), and read back the first time the user chats after a restart. The model
 * history is not saved: see {@link Conversation#toJson()}.
 */
@Extension
public class ConversationStore {

    private static final Logger LOGGER = Logger.getLogger(ConversationStore.class.getName());

    private final Map<String, Conversation> conversations = new ConcurrentHashMap<>();

    public static ConversationStore get() {
        return ExtensionList.lookupSingleton(ConversationStore.class);
    }

    public Conversation forUser(String userId) {
        return conversations.computeIfAbsent(userId, this::load);
    }

    /** Saves the transcript. Failures are logged, never thrown: a chat must not fail because of the disk. */
    public void save(Conversation conversation) {
        File file = fileFor(conversation.getUserId());
        synchronized (conversation.saveLock) {
            try {
                Files.createDirectories(file.getParentFile().toPath());
                try (AtomicFileWriter writer = new AtomicFileWriter(file.toPath(), StandardCharsets.UTF_8)) {
                    try {
                        writer.write(Json.write(conversation.toJson()));
                        writer.commit();
                    } finally {
                        writer.abort(); // removes the temporary file if commit was not reached; no-op after it
                    }
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.log(Level.WARNING, "Cannot save the MajorDome conversation of " + conversation.getUserId(), e);
            }
        }
    }

    public void reset(String userId) {
        Conversation conversation = conversations.get(userId);
        if (conversation != null) {
            synchronized (conversation) {
                conversation.clear();
            }
        }
        File file = fileFor(userId);
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Cannot delete the saved MajorDome conversation of " + userId, e);
        }
    }

    private Conversation load(String userId) {
        Conversation conversation = new Conversation(userId);
        File file = fileFor(userId);
        if (!file.isFile()) {
            return conversation;
        }
        try {
            JsonNode root = Json.MAPPER.readTree(file);
            if (!userId.equals(root.path("user").asText(null))) {
                LOGGER.warning("Saved MajorDome conversation " + file + " belongs to another user: ignored");
                return conversation;
            }
            conversation.restore(root);
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Cannot read the saved MajorDome conversation of " + userId + ": starting a new one", e);
        }
        return conversation;
    }

    static File directory() {
        return new File(new File(Jenkins.get().getRootDir(), "majordome"), "conversations");
    }

    static File fileFor(String userId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(userId.getBytes(StandardCharsets.UTF_8));
            return new File(directory(), HexFormat.of().formatHex(hash) + ".json");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
