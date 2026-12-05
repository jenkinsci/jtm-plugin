package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import org.htmlunit.Page;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: the run list ({@code /jtm/runs/}) and the dashboard's "Recent test runs"
 * table must show the numeric pass rate, not just a bare "%".
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmRunListPassRateRenderTest {

    private TestRun createRunWithTwoOfThreePassed() {
        TestCaseService service = TestCaseService.get();
        TestRunService runService = TestRunService.get();
        TestCase tc1 = service.createTestCase("Rate tc1", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestCase tc2 = service.createTestCase("Rate tc2", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestCase tc3 = service.createTestCase("Rate tc3", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestRun run = runService.createAdHocRun(
            "Pass rate run", "manual", 1, "", "", List.of(tc1.getId(), tc2.getId(), tc3.getId()), "u", "");
        runService.addResult(run.getId(), new TestCaseResult(tc1.getId(), TestCaseResult.TestResultStatus.PASSED, 10L), false);
        runService.addResult(run.getId(), new TestCaseResult(tc2.getId(), TestCaseResult.TestResultStatus.PASSED, 10L), false);
        runService.addResult(run.getId(), new TestCaseResult(tc3.getId(), TestCaseResult.TestResultStatus.FAILED, 10L), false);
        return run;
    }

    private String render(JenkinsRule j, String path) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        Page page = wc.getPage(j.getURL() + path);
        assertThat(page.getWebResponse().getStatusCode()).isEqualTo(200);
        return page.getWebResponse().getContentAsString();
    }

    @Test
    public void testRunList_showsNumericPassRate(JenkinsRule j) throws Exception {
        createRunWithTwoOfThreePassed();
        String html = render(j, "jtm/runs/");
        assertThat(html).contains("Pass rate run");
        assertThat(html).containsPattern("class=\"jtm-runs-pct\">\\s*66\\.7%");
        assertThat(html).doesNotContain("formatNumber");
    }

    @Test
    public void dashboardRecentRuns_showsNumericPassRate(JenkinsRule j) throws Exception {
        createRunWithTwoOfThreePassed();
        String html = render(j, "jtm/");
        assertThat(html).contains("Pass rate run");
        assertThat(html).containsPattern("class=\"jtm-pct\">\\s*66\\.7%");
        assertThat(html).doesNotContain("formatNumber");
    }
}
