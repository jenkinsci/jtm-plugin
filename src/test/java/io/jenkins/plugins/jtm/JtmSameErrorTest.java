package io.jenkins.plugins.jtm;

import hudson.security.csrf.CrumbIssuer;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult.TestResultStatus;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult.TriageState;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.SameError;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Same-error groups and the analysis report in the JTM run view. */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmSameErrorTest {

    private static final String E500 = "Expected status code <200> but was <500>.";

    private TestRunService runs;
    private TestRun run;
    private TestCase pay;
    private TestCase refund;
    private TestCase cancel;
    private TestCase login;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        TestCaseService cases = TestCaseService.get();
        runs = TestRunService.get();
        pay = cases.createTestCase("payWithCard", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "u", "com.shop.CheckoutTest");
        refund = cases.createTestCase("refund", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "u", "com.shop.CheckoutTest");
        cancel = cases.createTestCase("cancel", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "u", "com.shop.OrderTest");
        login = cases.createTestCase("login", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "u", "com.shop.LoginTest");
        run = runs.createAdHocRun("Nightly", "shop/nightly", 88, "main", "", List.of(), "u", "");
        runs.addResult(run.getId(), failed(pay, E500), false);
        runs.addResult(run.getId(), failed(refund, "Expected status code <200>\n   but was <500>."), false); // same after whitespace
        runs.addResult(run.getId(), failed(cancel, "Expected status code <200> but was <503>."), false);    // different cause
        runs.addResult(run.getId(), new TestCaseResult(login.getId(), TestResultStatus.PASSED, 3L), false);
    }

    @Test
    public void clusters_groupOnlyTheSameMessage() {
        TestRun r = JtmStore.get().findRunById(run.getId()).orElseThrow();
        var clusters = SameError.clusters(r.getResults());
        assertThat(clusters.get(pay.getId())).containsExactly(pay.getId(), refund.getId());
        assertThat(clusters.get(refund.getId())).containsExactly(pay.getId(), refund.getId());
        assertThat(clusters).doesNotContainKeys(cancel.getId(), login.getId());
        assertThat(SameError.distinctErrors(r.getResults())).isEqualTo(2);
    }

    @Test
    public void clusters_messageStartingWithHash_groupsAndNeverCollidesWithMessagelessFailures() {
        TestCaseResult noMsg = new TestCaseResult(login.getId(), TestResultStatus.FAILED, 3L);
        List<TestCaseResult> results = List.of(
            failed(pay, "#" + login.getId()),
            failed(refund, "#" + login.getId()),
            noMsg,
            failed(cancel, "#" + cancel.getId()));
        var clusters = SameError.clusters(results);
        assertThat(clusters.get(pay.getId())).containsExactly(pay.getId(), refund.getId());
        assertThat(clusters.get(refund.getId())).containsExactly(pay.getId(), refund.getId());
        assertThat(clusters).doesNotContainKeys(login.getId(), cancel.getId());
        assertThat(SameError.distinctErrors(results)).isEqualTo(3);
        assertThat(SameError.groups(results).values()).extracting(List::size).containsExactly(2, 1, 1);
    }

    @Test
    public void runView_showsGroupsDistinctErrorsAndReportButton(JenkinsRule j) throws Exception {
        String html = IOUtils.toString(new URL(j.getURL() + "jtm/runs/" + run.getId() + "/"), StandardCharsets.UTF_8);
        assertThat(html).contains("data-jtm-distinct-errors=\"\">2</span>");
        assertThat(html).contains("same error ×2");
        assertThat(html).contains(">apply to all</button>");
        assertThat(html).contains("data-apply-url=\"/jenkins/jtm/runs/" + run.getId() + "/setTriageSameError\"");
        assertThat(html).contains("data-report-url=\"/jenkins/jtm/runs/" + run.getId() + "/triageReport\"");
        assertThat(html.split("same error ×", -1)).hasSize(3); // pay + refund, not cancel
    }

    @Test
    public void applyToSameError_copiesStateAndNote_neverTheStatus(JenkinsRule j) throws Exception {
        runs.setTriage(run.getId(), pay.getId(), TriageState.INVESTIGATED, "PSP sandbox down (SHOP-1234)", "alice");
        WebResponse wr = post(j, "setTriageSameError", pay.getId());
        assertThat(wr.getStatusCode()).isEqualTo(200);
        assertThat(wr.getContentAsString()).contains("\"triaged\":2").contains(refund.getId());

        TestCaseResult r = result(refund);
        assertThat(r.getTriageStateOrDefault()).isEqualTo(TriageState.INVESTIGATED);
        assertThat(r.getTriageNote()).isEqualTo("PSP sandbox down (SHOP-1234)");
        assertThat(r.getStatus()).isEqualTo(TestResultStatus.FAILED);
        assertThat(result(cancel).getTriageStateOrDefault()).isEqualTo(TriageState.NOT_INVESTIGATED);
    }

    @Test
    public void applyToSameError_needsSomethingToApply(JenkinsRule j) throws Exception {
        assertThat(post(j, "setTriageSameError", pay.getId()).getStatusCode()).isEqualTo(409);
        assertThat(post(j, "setTriageSameError", "TC-NOPE").getStatusCode()).isEqualTo(404);
        // an open failure with a note counts as investigated
        TestCaseResult p = result(pay);
        p.setTriageNote("look at PSP");
        runs.addResult(run.getId(), p, false);
        assertThat(post(j, "setTriageSameError", pay.getId()).getStatusCode()).isEqualTo(200);
        assertThat(result(refund).getTriageStateOrDefault()).isEqualTo(TriageState.INVESTIGATED);
    }

    @Test
    public void applyToSameError_withoutNote_keepsTheOtherNotes() {
        runs.setTriage(run.getId(), refund.getId(), TriageState.INVESTIGATED, "PSP sandbox down", "bob");
        runs.setTriage(run.getId(), pay.getId(), TriageState.INVESTIGATED, null, "alice");
        List<TestCaseResult> changed = runs.setTriageSameError(run.getId(), pay.getId(), "alice");
        assertThat(changed).hasSize(2);

        TestCaseResult r = result(refund);
        assertThat(r.getTriageStateOrDefault()).isEqualTo(TriageState.INVESTIGATED);
        assertThat(r.getTriageNote()).isEqualTo("PSP sandbox down");
        assertThat(r.getTriageBy()).isEqualTo("alice");
    }

    @Test
    public void applyToSameError_sourceWithoutMessage_changesTheSource() {
        TestCaseResult noMsg = new TestCaseResult(login.getId(), TestResultStatus.FAILED, 3L);
        runs.addResult(run.getId(), noMsg, false);
        runs.setTriage(run.getId(), login.getId(), TriageState.INVESTIGATED, "flaky", "alice");
        List<TestCaseResult> changed = runs.setTriageSameError(run.getId(), login.getId(), "bob");
        assertThat(changed).extracting(TestCaseResult::getTestCaseId).containsExactly(login.getId());
        assertThat(result(login).getTriageBy()).isEqualTo("bob");
        assertThat(result(pay).getTriageStateOrDefault()).isEqualTo(TriageState.NOT_INVESTIGATED);
    }

    @Test
    public void report_listsEachCauseOnceWithItsAnalysis(JenkinsRule j) throws Exception {
        runs.setTriage(run.getId(), cancel.getId(), TriageState.INVESTIGATED, "gateway timeout", "bob");
        JenkinsRule.WebClient wc = j.createWebClient();
        WebResponse wr = wc.getPage(j.getURL() + "jtm/runs/" + run.getId() + "/triageReport").getWebResponse();
        assertThat(wr.getContentType()).isEqualTo("text/markdown");
        String md = wr.getContentAsString(StandardCharsets.UTF_8);
        assertThat(md).startsWith("## Triage #88 shop/nightly\n");
        assertThat(md).contains("3 failures · 2 distinct errors · 1/3 triaged");
        assertThat(md).contains("### 2× Expected status code <200> but was <500>.");
        assertThat(md).contains("- [ ] **" + pay.getId() + "** payWithCard (com.shop.CheckoutTest) · open");
        assertThat(md).contains("- [x] **" + cancel.getId() + "** cancel (com.shop.OrderTest) · investigated – gateway timeout");
        assertThat(md.indexOf("### 2×")).isLessThan(md.indexOf("<503>")); // open groups first
        assertThat(md).doesNotContain(login.getId());

        WebResponse file = wc.getPage(j.getURL() + "jtm/runs/" + run.getId() + "/triageReport?download=1").getWebResponse();
        assertThat(file.getResponseHeaderValue("Content-Disposition")).isEqualTo("attachment; filename=\"triage-shop-nightly-88.md\"");
    }

    private static TestCaseResult failed(TestCase tc, String error) {
        TestCaseResult r = new TestCaseResult(tc.getId(), TestResultStatus.FAILED, 10L);
        r.setErrorMessage(error);
        return r;
    }

    private TestCaseResult result(TestCase tc) {
        return JtmStore.get().findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
    }

    private WebResponse post(JenkinsRule j, String action, String caseId) throws Exception {
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/runs/" + run.getId() + "/" + action), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        req.setRequestParameters(List.of(
            new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()),
            new NameValuePair("testCaseId", caseId)));
        req.setAdditionalHeader("X-Requested-With", "XMLHttpRequest");
        return wc.loadWebResponse(req);
    }
}
