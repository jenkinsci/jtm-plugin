package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.domain.TestStep;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import org.htmlunit.html.DomNode;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: in the expanded steps of a linked test case on the run detail page, the step
 * status dropdown must not be taller than the step comment box next to it.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmRunDetailStepRowLayoutTest {

    private static final String CSS =
        "/io/jenkins/plugins/jtm/ui/actions/TestRunDetailAction/run-detail.css";

    @Test
    public void stepRow_statusSelectUsesCompactStepControlClass(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Step layout tc", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "",
            List.of(), List.of(new TestStep(0, "Do", "Done")), "u");
        TestRun run = TestRunService.get().createAdHocRun(
            "Step layout run", "manual", 1, "", "", List.of(tc.getId()), "u", "");

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        HtmlPage page = wc.goTo("jtm/runs/" + run.getId() + "/");

        DomNode stepTable = page.querySelector(
            "tr.jtm-case-row[data-case-id='" + tc.getId() + "'] .jtm-step-table");
        assertThat((Object) stepTable).as("step table").isNotNull();
        assertThat((Object) stepTable.querySelector(
            ".jtm-step-status-wrap select.jtm-step-status-select[name='stepStatus']")).isNotNull();
        assertThat((Object) stepTable.querySelector("textarea.jtm-step-comment")).isNotNull();
    }

    @Test
    public void stepStatusSelectAndStepCommentShareOneHeight() throws Exception {
        String css;
        try (InputStream in = getClass().getResourceAsStream(CSS)) {
            assertThat(in).as(CSS).isNotNull();
            css = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String select = rule(css, ".jtm-step-table .jtm-step-status-select");
        String comment = rule(css, ".jtm-step-comment");

        String height = "var(--jtm-step-control-height)";
        assertThat(declaration(select, "height")).isEqualTo(height);
        assertThat(declaration(select, "min-height")).isEqualTo(height);
        assertThat(declaration(comment, "height")).isEqualTo(height);
        assertThat(declaration(comment, "min-height")).isEqualTo(height);
    }

    private static String rule(String css, String selector) {
        Matcher m = Pattern.compile("(?m)^\\s*" + Pattern.quote(selector) + "\\s*\\{([^}]*)\\}").matcher(css);
        assertThat(m.find()).as("CSS rule for " + selector).isTrue();
        return m.group(1);
    }

    private static String declaration(String body, String property) {
        Matcher m = Pattern.compile("(?:^|[;{\\s])" + Pattern.quote(property) + "\\s*:\\s*([^;]+);").matcher(body);
        assertThat(m.find()).as(property).isTrue();
        return m.group(1).trim();
    }
}
