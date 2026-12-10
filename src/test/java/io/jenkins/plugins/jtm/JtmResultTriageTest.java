package io.jenkins.plugins.jtm;

import hudson.security.csrf.CrumbIssuer;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult.TestResultStatus;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult.TriageState;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.commons.io.IOUtils;
import org.htmlunit.FormEncodingType;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.WebResponse;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Failure analysis (triage) per result: state + cause note, never the status. */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmResultTriageTest {

    private TestRunService runService;
    private JtmStore store;
    private TestRun run;
    private TestCase failing;
    private TestCase passing;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        TestCaseService service = TestCaseService.get();
        runService = TestRunService.get();
        store = JtmStore.get();
        failing = service.createTestCase("Checkout pays", TestCase.TestCaseType.AUTOMATED,
            TestCase.Priority.HIGH, "", List.of(), List.of(), "u");
        passing = service.createTestCase("Login", TestCase.TestCaseType.AUTOMATED,
            TestCase.Priority.HIGH, "", List.of(), List.of(), "u");
        run = runService.createAdHocRun("Nightly", "shop/nightly", 88, "", "",
            List.of(failing.getId(), passing.getId()), "u", "");
        TestCaseResult f = new TestCaseResult(failing.getId(), TestResultStatus.FAILED, 1200L);
        f.setErrorMessage("Expected status code <200> but was <500>.");
        runService.addResult(run.getId(), f, false);
        runService.addResult(run.getId(), new TestCaseResult(passing.getId(), TestResultStatus.PASSED, 300L), false);
    }

    @Test
    public void triageFields_jsonRoundTrip() throws Exception {
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule());
        TestCaseResult r = new TestCaseResult("TC-1", TestResultStatus.FAILED, 0L);
        r.setTriageState(TriageState.INVESTIGATED);
        r.setTriageNote("PSP sandbox down (SHOP-1234)");
        r.setTriageBy("alice");
        r.setTriageAt(Instant.parse("2026-12-05T10:00:00Z"));
        TestCaseResult r2 = om.readValue(om.writeValueAsString(r), TestCaseResult.class);
        assertThat(r2.getTriageState()).isEqualTo(TriageState.INVESTIGATED);
        assertThat(r2.getTriageNote()).isEqualTo("PSP sandbox down (SHOP-1234)");
        assertThat(r2.getTriageBy()).isEqualTo("alice");
        assertThat(r2.getTriageAt()).isEqualTo(Instant.parse("2026-12-05T10:00:00Z"));
        // Old data without triage fields still loads
        TestCaseResult old = om.readValue("{\"testCaseId\":\"TC-2\",\"status\":\"FAILED\"}", TestCaseResult.class);
        assertThat(old.getTriageStateOrDefault()).isEqualTo(TriageState.NOT_INVESTIGATED);
        assertThat(old.getTriageNoteValue()).isEmpty();
    }

    @Test
    public void formerStateResolved_readsAsInvestigated(JenkinsRule j) throws Exception {
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule());
        TestCaseResult stored = om.readValue(
            "{\"testCaseId\":\"TC-2\",\"status\":\"FAILED\",\"triageState\":\"RESOLVED\"}", TestCaseResult.class);
        assertThat(stored.getTriageState()).isEqualTo(TriageState.INVESTIGATED);
        // an older 3D facility may still send it
        WebResponse wr = post(j, failing.getId(), "triageState", "resolved");
        assertThat(wr.getStatusCode()).isEqualTo(200);
        assertThat(reload(failing.getId()).getTriageState()).isEqualTo(TriageState.INVESTIGATED);
        assertThat(TriageState.values()).containsExactly(TriageState.NOT_INVESTIGATED, TriageState.INVESTIGATED);
    }

    @Test
    public void reportingAResultAgain_keepsTheAnalysis() {
        TestRun r = new TestRun("r1", "job", 1);
        TestCaseResult first = new TestCaseResult("TC-1", TestResultStatus.FAILED, 0L);
        first.setTriageState(TriageState.INVESTIGATED);
        first.setTriageNote("flaky DB");
        r.addResult(first);
        r.addResult(new TestCaseResult("TC-1", TestResultStatus.FAILED, 5L)); // e.g. re-import
        TestCaseResult now = r.getResultFor("TC-1").orElseThrow();
        assertThat(now.getDurationMs()).isEqualTo(5L);
        assertThat(now.getTriageState()).isEqualTo(TriageState.INVESTIGATED);
        assertThat(now.getTriageNote()).isEqualTo("flaky DB");
    }

    @Test
    public void setTriage_savesStateAndNote_neverTheStatus(JenkinsRule j) throws Exception {
        WebResponse wr = post(j, failing.getId(), "triageState", "INVESTIGATED", "triageNote", "PSP sandbox down");
        assertThat(wr.getStatusCode()).isEqualTo(200);
        String json = wr.getContentAsString();
        assertThat(json).contains("\"ok\":true", "\"triageState\":\"INVESTIGATED\"", "\"status\":\"FAILED\"",
            "\"triageNote\":\"PSP sandbox down\"",
            "\"triaged\":1", "\"failures\":1");

        TestCaseResult res = reload(failing.getId());
        assertThat(res.getStatus()).isEqualTo(TestResultStatus.FAILED);
        assertThat(res.getTriageState()).isEqualTo(TriageState.INVESTIGATED);
        assertThat(res.getTriageNote()).isEqualTo("PSP sandbox down");
        assertThat(res.getTriageAt()).isNotNull();

        // Only the state: the note is kept
        post(j, failing.getId(), "triageState", "INVESTIGATED");
        assertThat(reload(failing.getId()).getTriageNote()).isEqualTo("PSP sandbox down");
        // Blank note clears it, state is kept
        post(j, failing.getId(), "triageNote", "  ");
        res = reload(failing.getId());
        assertThat(res.getTriageNote()).isNull();
        assertThat(res.getTriageState()).isEqualTo(TriageState.INVESTIGATED);
    }

    @Test
    public void getTriage_listsFailuresWithTheirAnalysis(JenkinsRule j) throws Exception {
        post(j, failing.getId(), "triageNote", "PSP sandbox down");
        JenkinsRule.WebClient wc = j.createWebClient();
        WebResponse wr = wc.goTo("jtm/runs/" + run.getId() + "/triage", "application/json").getWebResponse();
        assertThat(wr.getStatusCode()).isEqualTo(200);
        String json = wr.getContentAsString();
        assertThat(json).contains("\"runId\":\"" + run.getId() + "\"", "\"triaged\":1", "\"failures\":1",
            "\"testCaseId\":\"" + failing.getId() + "\"", "\"triageState\":\"INVESTIGATED\"",
            "\"triageNote\":\"PSP sandbox down\"", "\"status\":\"FAILED\"");
        assertThat(json).doesNotContain(passing.getId());
    }

    @Test
    public void writingANote_marksAnOpenFailureInvestigated(JenkinsRule j) throws Exception {
        WebResponse wr = post(j, failing.getId(), "triageNote", "NPE in customer.address");
        assertThat(wr.getStatusCode()).isEqualTo(200);
        assertThat(reload(failing.getId()).getTriageState()).isEqualTo(TriageState.INVESTIGATED);
    }

    @Test
    public void setTriage_rejectsBadInput(JenkinsRule j) throws Exception {
        assertThat(post(j, "TC-NOPE", "triageState", "INVESTIGATED").getStatusCode()).isEqualTo(404);
        assertThat(post(j, failing.getId(), "triageState", "FIXED").getStatusCode()).isEqualTo(400);
        assertThat(post(j, "", "triageState", "INVESTIGATED").getStatusCode()).isEqualTo(400);
        assertThat(reload(failing.getId()).hasTriage()).isFalse();
    }

    @Test
    public void linksInTheNote_areClickableChips(JenkinsRule j) throws Exception {
        post(j, failing.getId(), "triageNote", "PSP down, see https://jira.example.com/browse/PAY-123. javascript:alert(1)");
        String html = page(j, run);
        java.util.regex.Matcher chip = java.util.regex.Pattern
            .compile("<a [^>]*class=\"jtm-triage__link\"[^>]*>PAY-123</a>").matcher(html);
        assertThat(chip.find()).as("link chip").isTrue();
        assertThat(chip.group()).contains("href=\"https://jira.example.com/browse/PAY-123\"", "target=\"_blank\"",
            "rel=\"noopener noreferrer\"");
        assertThat(html).doesNotContain("href=\"javascript:");
    }

    @Test
    public void linkedRunPage_showsAnalysisOnlyForFailures(JenkinsRule j) throws Exception {
        String html = page(j, run);
        assertThat(html).contains("data-triage-url=\"/jenkins/jtm/runs/" + run.getId() + "/setTriage\"");
        assertThat(html).contains("data-test-case-id=\"" + failing.getId() + "\"");
        assertThat(html).doesNotContain("data-test-case-id=\"" + passing.getId() + "\"");
        assertThat(html).contains("data-jtm-triaged=\"\">0</span>/1");
    }

    @Test
    public void resultsTable_showsAnalysisAndError(JenkinsRule j) throws Exception {
        TestRun imported = runService.createAdHocRun("Import", "shop/nightly", 89, "", "", List.of(), "u", "");
        TestCaseResult f = new TestCaseResult(failing.getId(), TestResultStatus.BLOCKED, 10L);
        f.setErrorMessage("Expected status code <200> but was <500>.");
        f.setTriageNote("PSP sandbox down");
        f.setTriageState(TriageState.INVESTIGATED);
        runService.addResult(imported.getId(), f, false);
        runService.addResult(imported.getId(), new TestCaseResult(passing.getId(), TestResultStatus.PASSED, 1L), false);

        String html = page(j, imported);
        assertThat(html).contains("<th>Analysis</th>");
        assertThat(html).contains("data-triage-url=\"/jenkins/jtm/runs/" + imported.getId() + "/setTriage\"");
        assertThat(html).doesNotContain("data-test-case-id=\"" + passing.getId() + "\"");
        assertThat(html).contains("Expected status code &lt;200&gt; but was &lt;500&gt;.");
        assertThat(html).contains(">PSP sandbox down</textarea>");
        assertThat(html).contains("<option value=\"INVESTIGATED\" selected=\"selected\">");
        assertThat(html).contains("data-jtm-triaged=\"\">1</span>/1");
    }

    private static String page(JenkinsRule j, TestRun r) throws Exception {
        return IOUtils.toString(new URL(j.getURL() + "jtm/runs/" + r.getId() + "/"), StandardCharsets.UTF_8);
    }

    private WebResponse post(JenkinsRule j, String caseId, String... params) throws Exception {
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        WebRequest req = new WebRequest(
            new URL(j.getURL() + "jtm/runs/" + run.getId() + "/setTriage"), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        List<NameValuePair> pairs = new ArrayList<>();
        pairs.add(new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()));
        pairs.add(new NameValuePair("testCaseId", caseId));
        for (int i = 0; i < params.length; i += 2) {
            pairs.add(new NameValuePair(params[i], params[i + 1]));
        }
        req.setRequestParameters(pairs);
        req.setAdditionalHeader("X-Requested-With", "XMLHttpRequest");
        return wc.loadWebResponse(req);
    }

    private TestCaseResult reload(String caseId) {
        return store.findRunById(run.getId()).orElseThrow().getResultFor(caseId).orElseThrow();
    }
}
