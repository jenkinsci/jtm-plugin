package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import org.htmlunit.FormEncodingType;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.net.URL;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An empty or overlong title in the edit form must lead back to the form with a message,
 * not to an HTTP 500.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmEditTitleValidationTest {

    private TestCase tc;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        j.jenkins.setCrumbIssuer(null);
        tc = TestCaseService.get().createTestCase(
            "Original title", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "setup");
    }

    @Test
    public void blankTitle_redirectsToEditFormWithError(JenkinsRule j) throws Exception {
        HtmlPage page = postEdit(j, "   ");

        assertThat(page.getWebResponse().getStatusCode()).isEqualTo(200);
        assertThat(page.getUrl().toString())
            .contains("/jtm/testcases/" + tc.getId() + "/edit?error=title_required");
        assertThat(page.asNormalizedText()).contains("Title is required.");
        assertThat(currentTitle()).isEqualTo("Original title");
    }

    @Test
    public void overlongTitle_redirectsToEditFormWithError(JenkinsRule j) throws Exception {
        HtmlPage page = postEdit(j, "x".repeat(TestCaseService.MAX_TITLE_LENGTH + 1));

        assertThat(page.getWebResponse().getStatusCode()).isEqualTo(200);
        assertThat(page.getUrl().toString())
            .contains("/jtm/testcases/" + tc.getId() + "/edit?error=title_too_long");
        assertThat(page.asNormalizedText())
            .contains("Title must not exceed " + TestCaseService.MAX_TITLE_LENGTH + " characters.");
        assertThat(currentTitle()).isEqualTo("Original title");
    }

    @Test
    public void titleAtMaxLength_isSaved(JenkinsRule j) throws Exception {
        String max = "y".repeat(TestCaseService.MAX_TITLE_LENGTH);
        HtmlPage page = postEdit(j, "  " + max + "  ");

        assertThat(page.getWebResponse().getStatusCode()).isEqualTo(200);
        assertThat(currentTitle()).isEqualTo(max);
    }

    private HtmlPage postEdit(JenkinsRule j, String title) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
            wc.getOptions().setJavaScriptEnabled(false);
            WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/edittestcase"), HttpMethod.POST);
            req.setEncodingType(FormEncodingType.URL_ENCODED);
            req.setRequestParameters(List.of(
                new NameValuePair("jtmCaseId", tc.getId()),
                new NameValuePair("title", title)));
            return wc.getPage(req);
        }
    }

    private String currentTitle() {
        return TestCaseService.get().getByIdOrThrow(tc.getId()).getTitle();
    }
}
