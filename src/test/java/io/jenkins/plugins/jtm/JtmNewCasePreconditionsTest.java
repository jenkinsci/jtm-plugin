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
 * The new test case form must offer the Preconditions field and store its value,
 * just like the edit form does.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmNewCasePreconditionsTest {

    @BeforeEach
    public void setUp(JenkinsRule j) {
        j.jenkins.setCrumbIssuer(null);
    }

    @Test
    public void newCaseForm_showsPreconditionsField(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.getOptions().setJavaScriptEnabled(false);
            HtmlPage page = wc.goTo("jtm/testcases/newcase");

            assertThat(page.getElementsByName("preconditions")).hasSize(1);
            assertThat(page.asNormalizedText()).contains("Preconditions");
        }
    }

    @Test
    public void savecase_storesPreconditions(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.getOptions().setJavaScriptEnabled(false);
            WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/savecase"), HttpMethod.POST);
            req.setEncodingType(FormEncodingType.URL_ENCODED);
            req.setRequestParameters(List.of(
                new NameValuePair("title", "Login works"),
                new NameValuePair("preconditions", "User account exists")));
            wc.getPage(req);
        }

        List<TestCase> all = TestCaseService.get().findAll();
        assertThat(all).hasSize(1);
        assertThat(all.get(0).getPreconditions()).isEqualTo("User account exists");
    }
}
