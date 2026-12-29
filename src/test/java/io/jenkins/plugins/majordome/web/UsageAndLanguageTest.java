package io.jenkins.plugins.majordome.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.Item;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import io.jenkins.plugins.majordome.usage.UsageStore;
import io.jenkins.plugins.majordome.util.Json;
import java.net.URL;
import java.util.Locale;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.jvnet.localizer.LocaleProvider;
import org.kohsuke.stapler.Stapler;
import org.kohsuke.stapler.StaplerRequest2;

/** Token budget, usage endpoint and the Italian interface. Every scripted model call uses 10 + 5 tokens. */
@WithJenkins
class UsageAndLanguageTest {

    private JenkinsRule j;
    private ScriptedProvider model;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ, Item.READ, MajorDomePermissions.USE).everywhere().to("dev"));
        model = new ScriptedProvider();
        MajorDomeConfiguration.get().setProvider(model);
    }

    private JenkinsRule.WebClient client(String user, String language) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().withThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setJavaScriptEnabled(false);
        if (language != null) {
            wc.addRequestHeader("Accept-Language", language);
        }
        return wc.login(user);
    }

    private Page chat(JenkinsRule.WebClient wc, String message) throws Exception {
        JsonNode issuer = Json.parse(wc.goTo("crumbIssuer/api/json", "application/json").getWebResponse().getContentAsString());
        WebRequest req = new WebRequest(new URL(j.getURL(), "majordome/chat"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.path("crumbRequestField").asText(), issuer.path("crumb").asText());
        req.setRequestBody(Json.object().put("message", message).toString());
        return wc.getPage(req);
    }

    private static JsonNode usage(JenkinsRule.WebClient wc) throws Exception {
        return Json.parse(wc.goTo("majordome/usage", "application/json").getWebResponse().getContentAsString());
    }

    @Test
    void usersAndGroupsCanHaveTheirOwnBudget() throws Exception {
        JenkinsRule.DummySecurityRealm realm = j.createDummySecurityRealm();
        realm.addGroups("dev", "team-a", "team-b");
        realm.addGroups("ops", "team-a");
        j.jenkins.setSecurityRealm(realm);
        hudson.model.User.getById("dev", true);
        hudson.model.User.getById("ops", true);
        hudson.model.User.getById("guest", true);
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        config.setMonthlyTokenBudget(100);
        config.setBudgetOverrides("team-a = 1000\nteam-b = 0\nops = 50\nbroken line\nx = lots");

        assertEquals(0, config.budgetFor("dev"), "among groups the most generous: no limit");
        assertEquals(50, config.budgetFor("ops"), "the user's own line wins over its groups");
        assertEquals(100, config.budgetFor("guest"), "no line: the monthly budget");
        assertEquals(100, config.budgetFor("nobody"));
        assertEquals(null, UsageStore.get().remaining("dev"));
        assertEquals(50L, UsageStore.get().remaining("ops"));
    }

    @Test
    void countsTokensAndStopsAtTheBudget() throws Exception {
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        config.setMonthlyTokenBudget(30);
        config.setInputCostPerMillionTokens(1_000_000);
        config.setOutputCostPerMillionTokens(2_000_000);
        model.text("one").text("two");
        JenkinsRule.WebClient wc = client("dev", null);

        assertEquals(200, chat(wc, "first").getWebResponse().getStatusCode());
        assertEquals(200, chat(wc, "second").getWebResponse().getStatusCode());

        JsonNode u = usage(wc);
        assertEquals(30, u.path("tokens").asLong());
        assertEquals(20, u.path("inputTokens").asLong());
        assertEquals(2, u.path("requests").asLong());
        assertEquals(30, u.path("budget").asLong());
        assertEquals(0, u.path("remaining").asLong());
        assertEquals(40.0, u.path("cost").asDouble(), 0.001, "10 + 2 × 5 per call");
        assertFalse(u.has("users"), "only administrators see everyone");

        Page refused = chat(wc, "third");
        assertEquals(429, refused.getWebResponse().getStatusCode());
        assertTrue(refused.getWebResponse().getContentAsString().contains("monthly allowance"),
                refused.getWebResponse().getContentAsString());
        assertEquals(2, model.requests().size(), "the model is not called once the budget is used up");

        // Saved: a new store (as after a restart) reads the same numbers.
        assertEquals(30, new UsageStore().of("dev", UsageStore.currentMonth()).totalTokens());
    }

    @Test
    void administratorsSeeEveryUser() throws Exception {
        model.text("hi");
        chat(client("dev", null), "hello");

        JsonNode u = usage(client("admin", null));
        assertEquals("dev", u.path("users").path(0).path("user").asText());
        assertEquals(15, u.path("users").path(0).path("tokens").asLong());
        assertFalse(u.has("remaining"), "no budget configured");
        assertFalse(u.path("users").path(0).has("cost"), "no prices configured");
    }

    @Test
    void interfaceFollowsTheJenkinsLocale() throws Exception {
        JenkinsRule.WebClient italian = client("dev", "it-IT,it;q=0.9");
        assertTrue(italian.goTo("majordome").getWebResponse().getContentAsString().contains("data-lang=\"it\""));
        Page empty = chat(italian, "   ");
        assertEquals(400, empty.getWebResponse().getStatusCode());
        assertTrue(empty.getWebResponse().getContentAsString().contains("Messaggio vuoto"));

        JenkinsRule.WebClient english = client("dev", "en-US");
        assertTrue(english.goTo("majordome").getWebResponse().getContentAsString().contains("data-lang=\"en\""));
    }

    @Test
    void configurationPageIsTranslated() throws Exception {
        // A running Jenkins (WebAppMain) localizes by request; JenkinsRule does not set this up.
        LocaleProvider.setProvider(new LocaleProvider() {
            @Override
            public Locale get() {
                StaplerRequest2 req = Stapler.getCurrentRequest2();
                return req != null ? req.getLocale() : Locale.getDefault();
            }
        });
        try {
            String italian = client("admin", "it").goTo("manage/configure").getWebResponse().getContentAsString();
            assertTrue(italian.contains("assistente AI"));
            assertTrue(italian.contains("Budget mensile di token per utente"));
            assertTrue(italian.contains("con i segreti oscurati"));

            // Labels with parentheses are keys (Jelly reads "(...)" as arguments): English must show the text.
            String english = client("admin", "en").goTo("manage/configure").getWebResponse().getContentAsString();
            assertTrue(english.contains("Monthly token budget per user (0 = no limit)"));
            assertTrue(english.contains("Allow sending build console logs (with secrets redacted)"));
            assertFalse(english.contains(">monthlyTokenBudget<"));
        } finally {
            LocaleProvider.setProvider(LocaleProvider.DEFAULT);
        }
    }
}
