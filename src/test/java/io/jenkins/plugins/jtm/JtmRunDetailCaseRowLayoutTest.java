package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.DomNode;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: on the run detail page, the result dropdown, the assignee dropdown and the
 * remove (×) button of a linked test case must share one flex row instead of the remove
 * form being a separate block that wraps below the assignee dropdown.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmRunDetailCaseRowLayoutTest {

    @Test
    public void linkedCaseRow_resultAssigneeAndRemoveShareOneControlsRow(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Layout tc", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestRun run = TestRunService.get().createAdHocRun(
            "Layout run", "manual", 1, "", "", List.of(tc.getId()), "u", "");

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        HtmlPage page = wc.goTo("jtm/runs/" + run.getId() + "/");

        DomNode row = page.querySelector("tr.jtm-case-row[data-case-id='" + tc.getId() + "']");
        assertThat((Object) row).isNotNull();
        DomNode controls = row.querySelector(".jtm-case-controls");
        assertThat((Object) controls).as("controls row").isNotNull();

        List<String> childClasses = new ArrayList<>();
        for (DomElement child : ((DomElement) controls).getChildElements()) {
            childClasses.add(child.getAttribute("class"));
        }
        assertThat(childClasses).hasSize(2);
        assertThat(childClasses.get(0)).contains("jtm-inline-result-form");
        assertThat(childClasses.get(1)).contains("jtm-unlink-form-inline");

        DomNode resultForm = controls.querySelector(".jtm-inline-result-form");
        assertThat((Object) resultForm.querySelector(".jtm-result-select-wrap select[name='resultStatus']")).isNotNull();
        assertThat((Object) resultForm.querySelector(".jtm-assignee-select-wrap select[name='assignedTo']")).isNotNull();
        assertThat((Object) controls.querySelector(".jtm-unlink-form-inline .jtm-remove-x")).isNotNull();
    }
}
