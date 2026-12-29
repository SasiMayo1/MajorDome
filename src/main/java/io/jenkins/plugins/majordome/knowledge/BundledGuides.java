package io.jenkins.plugins.majordome.knowledge;

import hudson.Extension;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Short guides on Jenkins written for the assistant, bundled with the plugin in {@code knowledge/*.md} and
 * listed in {@code knowledge/index.txt}. Each starts with {@code # Title} and a {@code keywords:} line in
 * English and Italian, so that a question in either language finds it.
 */
@Extension
public class BundledGuides implements JenkinsDocs {

    private static final Logger LOGGER = Logger.getLogger(BundledGuides.class.getName());

    private volatile List<GuideFiles.Guide> guides;

    List<GuideFiles.Guide> guides() {
        List<GuideFiles.Guide> g = guides;
        if (g == null) {
            g = load();
            guides = g;
        }
        return g;
    }

    @Override
    public List<Doc> search(Query query, int max) {
        return GuideFiles.search(guides(), query, max, "MajorDome guide");
    }

    private static List<GuideFiles.Guide> load() {
        List<GuideFiles.Guide> out = new ArrayList<>();
        for (String id : lines("index.txt")) {
            if (id.isBlank() || id.startsWith("#")) {
                continue;
            }
            List<String> lines = lines(id.trim() + ".md");
            if (lines.isEmpty()) {
                LOGGER.warning("MajorDome guide " + id + " is listed but missing");
                continue;
            }
            out.add(GuideFiles.parse(id.trim(), String.join("\n", lines)));
        }
        return List.copyOf(out);
    }

    private static List<String> lines(String name) {
        List<String> out = new ArrayList<>();
        try (InputStream in = BundledGuides.class.getResourceAsStream("guides/" + name)) {
            if (in == null) {
                return out;
            }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Cannot read MajorDome guide " + name, e);
        }
        return out;
    }
}
