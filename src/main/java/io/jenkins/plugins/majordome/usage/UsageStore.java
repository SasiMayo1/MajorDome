package io.jenkins.plugins.majordome.usage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.util.AtomicFileWriter;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.util.Json;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * Tokens used per user and calendar month (UTC), saved in {@code $JENKINS_HOME/majordome/usage.json}.
 * Every model call is counted, including the ones of turns that later failed. The last {@link
 * #MONTHS_KEPT} months are kept.
 */
@Extension
public class UsageStore {

    private static final Logger LOGGER = Logger.getLogger(UsageStore.class.getName());
    static final int MONTHS_KEPT = 13;

    /** Month ("2026-12") → user id → counters. Guarded by {@code this}. */
    private final TreeMap<String, Map<String, Usage>> months = new TreeMap<>();
    private boolean loaded;

    public static UsageStore get() {
        return ExtensionList.lookupSingleton(UsageStore.class);
    }

    /** What one user used in one month, with its estimated cost (null when no prices are configured). */
    public record Usage(String userId, long inputTokens, long outputTokens, long requests) {

        public long totalTokens() {
            return inputTokens + outputTokens;
        }

        Usage plus(long in, long out) {
            return new Usage(userId, inputTokens + in, outputTokens + out, requests + 1);
        }

        /** Estimated cost from the configured prices per million tokens, or null if none is set. */
        @CheckForNull
        public Double cost(MajorDomeConfiguration config) {
            double inPrice = config.getInputCostPerMillionTokens();
            double outPrice = config.getOutputCostPerMillionTokens();
            if (inPrice <= 0 && outPrice <= 0) {
                return null;
            }
            return (inputTokens * inPrice + outputTokens * outPrice) / 1_000_000d;
        }
    }

    public static YearMonth currentMonth() {
        return YearMonth.now(ZoneOffset.UTC);
    }

    public synchronized void record(String userId, long inputTokens, long outputTokens) {
        load();
        String month = currentMonth().toString();
        months.computeIfAbsent(month, m -> new HashMap<>())
                .merge(userId, new Usage(userId, inputTokens, outputTokens, 1), (old, n) -> old.plus(inputTokens, outputTokens));
        while (months.size() > MONTHS_KEPT) {
            months.pollFirstEntry();
        }
        save();
    }

    public synchronized Usage of(String userId, YearMonth month) {
        load();
        Map<String, Usage> users = months.get(month.toString());
        Usage usage = users == null ? null : users.get(userId);
        return usage != null ? usage : new Usage(userId, 0, 0, 0);
    }

    /** Every user of the month, most tokens first. */
    public synchronized List<Usage> all(YearMonth month) {
        load();
        List<Usage> out = new ArrayList<>(months.getOrDefault(month.toString(), Map.of()).values());
        out.sort(Comparator.comparingLong(Usage::totalTokens).reversed().thenComparing(Usage::userId));
        return out;
    }

    /** Tokens the user may still use this month, or null when there is no budget. */
    @CheckForNull
    public Long remaining(String userId) {
        long budget = MajorDomeConfiguration.get().getMonthlyTokenBudget();
        if (budget <= 0) {
            return null;
        }
        return Math.max(0, budget - of(userId, currentMonth()).totalTokens());
    }

    static File file() {
        return new File(new File(Jenkins.get().getRootDir(), "majordome"), "usage.json");
    }

    private void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        File file = file();
        if (!file.isFile()) {
            return;
        }
        try {
            JsonNode root = Json.MAPPER.readTree(file);
            for (Iterator<Map.Entry<String, JsonNode>> m = root.path("months").fields(); m.hasNext(); ) {
                Map.Entry<String, JsonNode> month = m.next();
                Map<String, Usage> users = new HashMap<>();
                for (Iterator<Map.Entry<String, JsonNode>> u = month.getValue().fields(); u.hasNext(); ) {
                    Map.Entry<String, JsonNode> e = u.next();
                    JsonNode v = e.getValue();
                    users.put(e.getKey(), new Usage(e.getKey(), v.path("input").asLong(), v.path("output").asLong(),
                            v.path("requests").asLong()));
                }
                months.put(month.getKey(), users);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Cannot read MajorDome token usage from " + file + ": counting from zero", e);
        }
    }

    private void save() {
        ObjectNode root = Json.object();
        root.put("format", 1);
        ObjectNode byMonth = root.putObject("months");
        months.forEach((month, users) -> {
            ObjectNode m = byMonth.putObject(month);
            users.values().forEach(u -> m.putObject(u.userId())
                    .put("input", u.inputTokens())
                    .put("output", u.outputTokens())
                    .put("requests", u.requests()));
        });
        File file = file();
        try {
            Files.createDirectories(file.getParentFile().toPath());
            try (AtomicFileWriter writer = new AtomicFileWriter(file.toPath(), StandardCharsets.UTF_8)) {
                try {
                    writer.write(Json.write(root));
                    writer.commit();
                } finally {
                    writer.abort();
                }
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Cannot save MajorDome token usage to " + file, e);
        }
    }
}
