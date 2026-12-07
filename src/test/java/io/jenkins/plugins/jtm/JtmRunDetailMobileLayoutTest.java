package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.domain.TestStep;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.DomNode;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: on narrow (mobile) screens the "Test cases in this run" table kept its fixed
 * percentage columns, so the current result badge and the step status controls overlapped
 * neighbouring cells. Case and step rows must stack their cells, each labelled by its column.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmRunDetailMobileLayoutTest {

    private static final String CSS =
        "/io/jenkins/plugins/jtm/ui/actions/TestRunDetailAction/run-detail.css";

    @Test
    public void caseAndStepCellsCarryColumnLabels(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Mobile layout tc", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "",
            List.of(), List.of(new TestStep(0, "Do", "Done")), "u");
        TestRun run = TestRunService.get().createAdHocRun(
            "Mobile layout run", "manual", 1, "", "", List.of(tc.getId()), "u", "");

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        HtmlPage page = wc.goTo("jtm/runs/" + run.getId() + "/");

        DomNode row = page.querySelector("tr.jtm-case-row[data-case-id='" + tc.getId() + "']");
        assertThat((Object) row).as("case row").isNotNull();
        assertThat(cellLabels(row))
            .containsExactly("Test case", "Current", "Set result / assignee");

        DomNode stepRow = row.querySelector(".jtm-step-table > tbody > tr");
        assertThat((Object) stepRow).as("step row").isNotNull();
        assertThat(cellLabels(stepRow))
            .containsExactly("#", "Action", "Expected", "Status", "Comment");
    }

    @Test
    public void narrowScreensStackCaseAndStepCells() throws Exception {
        String css;
        try (InputStream in = getClass().getResourceAsStream(CSS)) {
            assertThat(in).as(CSS).isNotNull();
            css = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher media = Pattern.compile("@media\\s*\\(max-width:\\s*\\d+px\\)\\s*\\{").matcher(css);
        assertThat(media.find()).as("max-width media query").isTrue();
        String mobile = css.substring(media.end());

        for (String table : List.of(".jtm-run-cases-table", ".jtm-step-table")) {
            String cell = ".jenkins-table" + table + " > tbody > tr > td";
            Matcher block = Pattern.compile(
                Pattern.quote(cell) + "[^{}]*\\{[^}]*display:\\s*block;").matcher(mobile);
            assertThat(block.find()).as(cell + " stacked on narrow screens").isTrue();
            assertThat(mobile).contains(cell + "[data-label]::before");
            assertThat(mobile).contains("content: attr(data-label)");
        }
    }

    /** {@code data-label} of each direct {@code td} child of the given row. */
    private static List<String> cellLabels(DomNode row) {
        List<String> out = new ArrayList<>();
        for (DomNode c : row.getChildren()) {
            if (c instanceof DomElement e && "td".equals(e.getLocalName())) {
                out.add(e.getAttribute("data-label"));
            }
        }
        return out;
    }
}
