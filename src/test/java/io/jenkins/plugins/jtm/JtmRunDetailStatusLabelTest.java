package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.DomNode;
import org.htmlunit.html.HtmlOption;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: the run detail page shows readable result labels (e.g. "False positive")
 * instead of raw enum names; CSS classes and form values keep the enum names.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmRunDetailStatusLabelTest {

    @Test
    public void linkedCaseMatrix_showsReadableResultBadges(JenkinsRule j) throws Exception {
        TestCase fp = TestCaseService.get().createTestCase(
            "Label fp", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestCase open = TestCaseService.get().createTestCase(
            "Label pending", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestRun run = TestRunService.get().createAdHocRun(
            "Label run", "manual", 1, "", "", List.of(fp.getId(), open.getId()), "u", "");
        TestRunService.get().addResult(run.getId(),
            new TestCaseResult(fp.getId(), TestCaseResult.TestResultStatus.FALSE_POSITIVE, 0), false);

        HtmlPage page = page(j, run);

        DomNode fpBadge = page.querySelector(
            "tr.jtm-case-row[data-case-id='" + fp.getId() + "'] .jtm-badge.jtm-res--FALSE_POSITIVE");
        assertThat((Object) fpBadge).isNotNull();
        assertThat(fpBadge.getTextContent().trim()).isEqualTo("False positive");
        // The modifier keeps the badge CSS from uppercasing the label.
        assertThat(((DomElement) fpBadge).getAttribute("class")).contains("jtm-badge--label");

        DomNode pendingBadge = page.querySelector(
            "tr.jtm-case-row[data-case-id='" + open.getId() + "'] .jtm-badge.jtm-res--PENDING");
        assertThat((Object) pendingBadge).isNotNull();
        assertThat(pendingBadge.getTextContent().trim()).isEqualTo("Pending");
        assertThat(((DomElement) pendingBadge).getAttribute("class")).contains("jtm-badge--label");

        DomNode selected = page.querySelector(
            "tr.jtm-case-row[data-case-id='" + fp.getId() + "'] select[name='resultStatus'] option[selected]");
        assertThat((Object) selected).isNotNull();
        assertThat(((HtmlOption) selected).getValueAttribute()).isEqualTo("FALSE_POSITIVE");
    }

    @Test
    public void resultsTable_showsReadableStatus(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Label result", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestRun run = TestRunService.get().createAdHocRun(
            "Label results run", "manual", 1, "", "", List.of(), "u", "");
        TestRunService.get().addResult(run.getId(),
            new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.FALSE_POSITIVE, 0), false);

        HtmlPage page = page(j, run);

        DomNode badge = page.querySelector(
            ".jtm-run-results-table .jtm-badge.jtm-badge--label.jtm-res--FALSE_POSITIVE");
        assertThat((Object) badge).isNotNull();
        assertThat(badge.getTextContent().trim()).isEqualTo("False positive");
    }

    private static HtmlPage page(JenkinsRule j, TestRun run) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        return wc.goTo("jtm/runs/" + run.getId() + "/");
    }
}
