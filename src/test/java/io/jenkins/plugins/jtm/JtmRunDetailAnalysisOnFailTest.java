package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import org.htmlunit.html.DomNode;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.html.HtmlSelect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: setting a linked test case to FAILED on the run detail page must show
 * its analysis fields at once, without leaving and reopening the run.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmRunDetailAnalysisOnFailTest {

    @Test
    public void settingResultToFailed_showsAnalysisFieldsWithoutReopening(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Analysis tc", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestRun run = TestRunService.get().createAdHocRun(
            "Analysis run", "manual", 1, "", "", List.of(tc.getId()), "u", "");

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnScriptError(false);
        HtmlPage page = wc.goTo("jtm/runs/" + run.getId() + "/");
        wc.waitForBackgroundJavaScript(2000);
        assertThat((Object) caseRow(page, tc).querySelector(".jtm-case-triage")).isNull();

        HtmlSelect status = (HtmlSelect) caseRow(page, tc).querySelector("select[name='resultStatus']");
        status.setSelectedAttribute("FAILED", true);
        wc.waitForBackgroundJavaScript(5000);

        TestCaseResult saved = TestRunService.get().getByIdOrThrow(run.getId()).getResults().stream()
            .filter(r -> tc.getId().equals(r.getTestCaseId())).findFirst().orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);

        HtmlPage current = (HtmlPage) wc.getCurrentWindow().getEnclosedPage();
        DomNode triage = caseRow(current, tc).querySelector(".jtm-case-triage");
        assertThat((Object) triage).as("analysis fields after setting FAILED").isNotNull();
        assertThat((Object) triage.querySelector("form.jtm-triage textarea[name='triageNote']")).isNotNull();
    }

    private static DomNode caseRow(HtmlPage page, TestCase tc) {
        DomNode row = page.querySelector("tr.jtm-case-row[data-case-id='" + tc.getId() + "']");
        assertThat((Object) row).isNotNull();
        return row;
    }
}
