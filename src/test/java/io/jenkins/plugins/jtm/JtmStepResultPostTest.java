package io.jenkins.plugins.jtm;

import hudson.security.csrf.CrumbIssuer;
import io.jenkins.plugins.jtm.core.domain.ResultAttachment;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.domain.TestStep;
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
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * POST step results: {@code stepStatus} must be submitted (see {@code TestRunDetailAction#doAddStepResult}).
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmStepResultPostTest {

    private TestCaseService service;
    private TestRunService runService;
    private JtmStore store;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        service = TestCaseService.get();
        runService = TestRunService.get();
        store = JtmStore.get();
    }

    /** Same mapper shape as {@link io.jenkins.plugins.jtm.persistence.JtmStore} (field-backed stepStatuses). */
    @Test
    public void testCaseResult_stepStatuses_jsonRoundTrip() throws Exception {
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule());
        TestCaseResult r = new TestCaseResult("TC-1", TestCaseResult.TestResultStatus.PENDING, 0L);
        r.setStepStatuses(new ArrayList<>(List.of(TestStep.StepStatus.PASSED)));
        String json = om.writeValueAsString(r);
        assertThat(json).contains("PASSED");
        TestCaseResult r2 = om.readValue(json, TestCaseResult.class);
        assertThat(r2.getStepStatuses()).containsExactly(TestStep.StepStatus.PASSED);
    }

    @Test
    public void addStepResult_post_persistsStepStatuses(JenkinsRule j) throws Exception {
        List<TestStep> steps = List.of(
            new TestStep(0, "First", "e1"),
            new TestStep(1, "Second", "e2"));
        TestCase tc = service.createTestCase(
            "Case with steps",
            TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM,
            "",
            List.of(),
            steps,
            "u");

        TestRun run = runService.createAdHocRun(
            "Run steps", "manual", 1, "", "n", List.of(tc.getId()), "u", "");

        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();

        JenkinsRule.WebClient wc = j.createWebClient();
        WebRequest req = new WebRequest(
            new URL(j.getURL() + "jtm/runs/" + run.getId() + "/addStepResult"), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        List<NameValuePair> pairs = new ArrayList<>();
        pairs.add(new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()));
        pairs.add(new NameValuePair("testCaseId", tc.getId()));
        pairs.add(new NameValuePair("stepStatus", "PASSED"));
        pairs.add(new NameValuePair("stepStatus", "FAILED"));
        req.setRequestParameters(pairs);

        HtmlPage page = wc.getPage(req);
        assertThat(page.getUrl().toString()).contains("/jtm/runs/" + run.getId() + "/");

        TestRun reloaded = store.findRunById(run.getId()).orElseThrow();
        TestCaseResult res = reloaded.getResultFor(tc.getId()).orElseThrow();
        assertThat(res.getStepStatuses()).containsExactly(
            TestStep.StepStatus.PASSED,
            TestStep.StepStatus.FAILED);
        assertThat(res.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);
    }

    /** Same path as the run-detail JS: POST …/setStepStatus with stepIndex + stepStatus (XHR). */
    @Test
    public void setStepStatus_post_persistsAndReturnsJson(JenkinsRule j) throws Exception {
        List<TestStep> steps = List.of(
            new TestStep(0, "First", "e1"),
            new TestStep(1, "Second", "e2"));
        TestCase tc = service.createTestCase(
            "Case for setStepStatus",
            TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM,
            "",
            List.of(),
            steps,
            "u");

        TestRun run = runService.createAdHocRun(
            "Run setStep", "manual", 1, "", "n", List.of(tc.getId()), "u", "");

        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();

        JenkinsRule.WebClient wc = j.createWebClient();
        WebRequest req = new WebRequest(
            new URL(j.getURL() + "jtm/runs/" + run.getId() + "/setStepStatus"), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        List<NameValuePair> pairs = new ArrayList<>();
        pairs.add(new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()));
        pairs.add(new NameValuePair("testCaseId", tc.getId()));
        pairs.add(new NameValuePair("stepIndex", "1"));
        pairs.add(new NameValuePair("stepStatus", "PASSED"));
        req.setRequestParameters(pairs);
        req.setAdditionalHeader("X-Requested-With", "XMLHttpRequest");

        WebResponse wr = wc.loadWebResponse(req);
        assertThat(wr.getStatusCode()).isEqualTo(200);
        assertThat(wr.getContentAsString()).contains("\"ok\":true");

        TestRun reloaded = store.findRunById(run.getId()).orElseThrow();
        TestCaseResult res = reloaded.getResultFor(tc.getId()).orElseThrow();
        assertThat(res.getStepStatuses()).containsExactly(
            TestStep.StepStatus.NOT_RUN,
            TestStep.StepStatus.PASSED);
    }

    /** Two testers (tabs) saving different steps of the same case at once: no step change is lost. */
    @Test
    public void setStepStatus_parallelPosts_keepEveryStep(JenkinsRule j) throws Exception {
        int stepCount = 12;
        List<TestStep> steps = new ArrayList<>();
        for (int i = 0; i < stepCount; i++) {
            steps.add(new TestStep(i, "Step " + i, "e" + i));
        }
        TestCase tc = service.createTestCase(
            "Case for parallel steps", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM,
            "", List.of(), steps, "u");
        TestRun run = runService.createAdHocRun(
            "Run parallel", "manual", 1, "", "n", List.of(tc.getId()), "u", "");

        ExecutorService pool = Executors.newFixedThreadPool(stepCount);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> codes = new ArrayList<>();
            for (int i = 0; i < stepCount; i++) {
                String idx = String.valueOf(i);
                codes.add(pool.submit(() -> {
                    start.await();
                    return post(j, run.getId(), "setStepStatus",
                        new NameValuePair("testCaseId", tc.getId()),
                        new NameValuePair("stepIndex", idx),
                        new NameValuePair("stepStatus", "PASSED")).getStatusCode();
                }));
            }
            start.countDown();
            for (Future<Integer> code : codes) {
                assertThat(code.get(60, TimeUnit.SECONDS)).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }

        TestCaseResult res = store.findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(res.getStepStatuses()).hasSize(stepCount).containsOnly(TestStep.StepStatus.PASSED);
        assertThat(res.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.PASSED);
    }

    /** A manual status change must keep the imported error details and attachments. */
    @Test
    public void addResult_post_keepsImportedErrorDetails(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Imported failure", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM,
            "", List.of(), List.of(), "u");
        TestRun run = runService.createAdHocRun(
            "Run import", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        runService.addResult(run.getId(), importedFailure(tc.getId()), false);

        WebResponse wr = post(j, run.getId(), "addResult",
            new NameValuePair("testCaseId", tc.getId()),
            new NameValuePair("resultStatus", "FALSE_POSITIVE"));
        assertThat(wr.getStatusCode()).isLessThan(400);

        TestCaseResult res = store.findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(res.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FALSE_POSITIVE);
        assertImportedDetailsKept(res);
    }

    @Test
    public void setStepStatus_post_keepsImportedErrorDetails(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Imported failure with step", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM,
            "", List.of(), List.of(new TestStep(0, "Only", "e")), "u");
        TestRun run = runService.createAdHocRun(
            "Run import step", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        runService.addResult(run.getId(), importedFailure(tc.getId()), false);

        WebResponse wr = post(j, run.getId(), "setStepStatus",
            new NameValuePair("testCaseId", tc.getId()),
            new NameValuePair("stepIndex", "0"),
            new NameValuePair("stepStatus", "PASSED"));
        assertThat(wr.getStatusCode()).isEqualTo(200);

        TestCaseResult res = store.findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(res.getStepStatuses()).containsExactly(TestStep.StepStatus.PASSED);
        assertImportedDetailsKept(res);
    }

    @Test
    public void addStepResult_post_keepsImportedErrorDetails(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Imported failure with steps", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM,
            "", List.of(), List.of(new TestStep(0, "Only", "e")), "u");
        TestRun run = runService.createAdHocRun(
            "Run import steps", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        runService.addResult(run.getId(), importedFailure(tc.getId()), false);

        WebResponse wr = post(j, run.getId(), "addStepResult",
            new NameValuePair("testCaseId", tc.getId()),
            new NameValuePair("stepStatus", "PASSED"));
        assertThat(wr.getStatusCode()).isLessThan(400);

        TestCaseResult res = store.findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(res.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.PASSED);
        assertImportedDetailsKept(res);
    }

    private static TestCaseResult importedFailure(String caseId) {
        TestCaseResult r = new TestCaseResult(caseId, TestCaseResult.TestResultStatus.FAILED, 1234L);
        r.setErrorMessage("expected:<1> but was:<2>");
        r.setStackTrace("java.lang.AssertionError at Foo.java:1");
        r.setSystemOut("out");
        r.setSystemErr("err");
        r.setAttachments(List.of(new ResultAttachment("shot.png", "abc/shot.png", ResultAttachment.Kind.IMAGE, 10L)));
        return r;
    }

    private static void assertImportedDetailsKept(TestCaseResult res) {
        assertThat(res.getDurationMs()).isEqualTo(1234L);
        assertThat(res.getErrorMessage()).isEqualTo("expected:<1> but was:<2>");
        assertThat(res.getStackTrace()).isEqualTo("java.lang.AssertionError at Foo.java:1");
        assertThat(res.getSystemOut()).isEqualTo("out");
        assertThat(res.getSystemErr()).isEqualTo("err");
        assertThat(res.getAttachments()).extracting(ResultAttachment::getName).containsExactly("shot.png");
    }

    private static WebResponse post(JenkinsRule j, String runId, String action, NameValuePair... params)
            throws Exception {
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/runs/" + runId + "/" + action), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        List<NameValuePair> pairs = new ArrayList<>();
        pairs.add(new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()));
        pairs.addAll(List.of(params));
        req.setRequestParameters(pairs);
        return j.createWebClient().loadWebResponse(req);
    }

    @Test
    public void runDetailPage_rendersEmbeddedStepFormControls(JenkinsRule j) throws Exception {
        List<TestStep> steps = List.of(new TestStep(0, "Only", "e"));
        TestCase tc = service.createTestCase(
            "One step",
            TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM,
            "",
            List.of(),
            steps,
            "u");
        TestRun run = runService.createAdHocRun(
            "R", "manual", 1, "", "", List.of(tc.getId()), "u", "");

        String html = IOUtils.toString(
            new URL(j.getURL() + "jtm/runs/" + run.getId() + "/"), StandardCharsets.UTF_8);
        assertThat(html).contains("action=\"/jenkins/jtm/runs/" + run.getId() + "/addStepResult\"");
        assertThat(html).contains("name=\"stepStatus\"");
        assertThat(html).contains("data-step-save-url=\"/jenkins/jtm/runs/" + run.getId() + "/setStepStatus\"");
    }

    @Test
    public void runDetailPage_stepSelectsHaveDistinctDataStepIndex(JenkinsRule j) throws Exception {
        List<TestStep> steps = List.of(
            new TestStep(0, "A", "e1"),
            new TestStep(1, "B", "e2"));
        TestCase tc = service.createTestCase(
            "Two steps",
            TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM,
            "",
            List.of(),
            steps,
            "u");
        TestRun run = runService.createAdHocRun(
            "R2", "manual", 1, "", "", List.of(tc.getId()), "u", "");

        String html = IOUtils.toString(
            new URL(j.getURL() + "jtm/runs/" + run.getId() + "/"), StandardCharsets.UTF_8);
        assertThat(html).contains("data-step-index=\"0\"");
        assertThat(html).contains("data-step-index=\"1\"");
    }
}
