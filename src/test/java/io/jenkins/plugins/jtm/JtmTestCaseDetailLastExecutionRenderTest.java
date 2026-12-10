package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import org.htmlunit.Page;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: the "Last execution" card on the test case detail page must show the stored
 * last status and build instead of a placeholder ("—") or "#0".
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmTestCaseDetailLastExecutionRenderTest {

    private String render(JenkinsRule j, String path) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        Page page = wc.getPage(j.getURL() + path);
        assertThat(page.getWebResponse().getStatusCode()).isEqualTo(200);
        return page.getWebResponse().getContentAsString();
    }

    private static String lastExecutionCard(String html) {
        int start = html.indexOf("Last execution");
        assertThat(start).isGreaterThanOrEqualTo(0);
        int end = html.indexOf("Flaky score", start);
        assertThat(end).isGreaterThan(start);
        return html.substring(start, end);
    }

    @Test
    public void detailPage_showsLastStatusAndBuild(JenkinsRule j) throws Exception {
        TestCaseService service = TestCaseService.get();
        TestCase tc = service.createTestCase(
            "Last exec", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "u");
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.FAILED, "ci", 42, 0);

        String card = lastExecutionCard(render(j, "jtm/testcases/" + tc.getId() + "/"));
        assertThat(card).contains("FAILED");
        assertThat(card).containsPattern("<dt>Build</dt>\\s*<dd>#42</dd>");
        assertThat(card).doesNotContain("—");
    }

    @Test
    public void detailPage_statusBadgeIsColouredAndLastRunIsShown(JenkinsRule j) throws Exception {
        TestCaseService service = TestCaseService.get();
        TestCase tc = service.createTestCase(
            "Badge", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "u");
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.FAILED, "ci", 7, 0);

        String html = render(j, "jtm/testcases/" + tc.getId() + "/");
        assertThat(lastExecutionCard(html)).contains("jtm-badge jtm-badge--FAILED");
        assertThat(html).doesNotContainPattern(
            "Last run</span>\\s*<span class=\"jtm-muted-small\">—</span>");
    }

    @Test
    public void detailPage_neverRun_showsDashAsLastRun(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Never run", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");

        String html = render(j, "jtm/testcases/" + tc.getId() + "/");
        assertThat(html).containsPattern("Last run</span>\\s*<span class=\"jtm-muted-small\">—</span>");
    }

    @Test
    public void detailPage_hidesBuildZeroForManualStatusUpdate(JenkinsRule j) throws Exception {
        TestCaseService service = TestCaseService.get();
        TestCase tc = service.createTestCase(
            "Manual exec", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "tester", 0, 0);

        String card = lastExecutionCard(render(j, "jtm/testcases/" + tc.getId() + "/"));
        assertThat(card).contains("PASSED");
        assertThat(card).doesNotContain("#0");
    }
}
