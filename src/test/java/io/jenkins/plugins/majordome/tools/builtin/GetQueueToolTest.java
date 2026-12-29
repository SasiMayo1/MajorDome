package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import io.jenkins.plugins.majordome.util.Json;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.SleepBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class GetQueueToolTest {

    private static final long MIN = TimeUnit.MINUTES.toMillis(1);

    @Test
    void muchLongerMeansThreeTimesAndHalfAnHourMore() {
        assertTrue(GetQueueTool.isMuchLonger(100 * MIN, 10 * MIN));
        assertFalse(GetQueueTool.isMuchLonger(25 * MIN, 5 * MIN), "three times, but not half an hour more");
        assertFalse(GetQueueTool.isMuchLonger(50 * MIN, 20 * MIN), "half an hour more, but not three times");
        assertFalse(GetQueueTool.isMuchLonger(5 * 60 * MIN, -1), "no usual duration: six hours");
        assertTrue(GetQueueTool.isMuchLonger(7 * 60 * MIN, -1));
    }

    @Test
    void aBuildRunningAsUsualIsNotListed(JenkinsRule j) throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("slowish");
        p.getBuildersList().add(new SleepBuilder(60_000));
        FreeStyleBuild b = p.scheduleBuild2(0).waitForStart();
        try {
            JsonNode out = Json.parse(new GetQueueTool().execute(Json.object()));
            assertEquals(0, out.path("runningMuchLongerThanUsual").size(), out.toString());
        } finally {
            b.doStop();
            j.waitForCompletion(b);
        }
    }
}
