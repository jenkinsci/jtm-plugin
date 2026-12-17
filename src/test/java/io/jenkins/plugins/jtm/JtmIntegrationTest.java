package io.jenkins.plugins.jtm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import hudson.model.Result;
import hudson.security.csrf.CrumbIssuer;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.domain.TestStep;
import io.jenkins.plugins.jtm.core.domain.TestSuite;
import io.jenkins.plugins.jtm.core.service.QualityGateService;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.core.service.TestSuiteService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.apache.commons.io.IOUtils;
import org.htmlunit.FormEncodingType;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebResponse;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.html.HtmlSelect;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration test suite for JTM.
 *
 * NOTE: All enum values are referenced via their full qualified inner-class path
 * (e.g. TestCase.TestCaseStatus.PASSED, TestCaseResult.TestResultStatus.PASSED)
 * to avoid javac ambiguity — both enums share the same constant names.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmIntegrationTest {

    private TestCaseService service;
    private TestRunService runService;
    private JtmStore store;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        service = TestCaseService.get();
        runService = TestRunService.get();
        store   = JtmStore.get();
    }

    // ── TestCase CRUD ─────────────────────────────────────────────────────────

    @Test
    public void createTestCase_success() {
        TestCase tc = service.createTestCase(
            "Login Test",
            TestCase.TestCaseType.AUTOMATED,
            TestCase.Priority.HIGH,
            "tester");

        assertThat(tc.getId()).startsWith("TC-");
        assertThat(tc.getTitle()).isEqualTo("Login Test");
        assertThat(tc.getType()).isEqualTo(TestCase.TestCaseType.AUTOMATED);
        assertThat(tc.getPriority()).isEqualTo(TestCase.Priority.HIGH);
        assertThat(tc.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PENDING);
        assertThat(tc.getVersion()).isEqualTo(1);
        assertThat(tc.getFlakyScore()).isEqualTo(0);
        assertThat(tc.getCreatedBy()).isEqualTo("tester");
        assertThat(tc.isFlaky()).isFalse();
    }

    @Test
    public void createTestCase_withStepsDescriptionTags_persisted() {
        List<TestStep> raw = new ArrayList<>();
        TestStep s1 = new TestStep();
        s1.setOrderIndex(1);
        s1.setAction("Open login page");
        s1.setExpectedResult("Form visible");
        raw.add(s1);
        TestStep empty = new TestStep();
        empty.setAction("");
        empty.setExpectedResult("");
        raw.add(empty);

        TestCase tc = service.createTestCase(
            "Manual flow",
            TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM,
            "Short description",
            List.of("smoke", "login"),
            raw,
            "qa");

        assertThat(tc.getDescription()).isEqualTo("Short description");
        assertThat(tc.getTags()).containsExactly("smoke", "login");
        assertThat(tc.getSteps()).hasSize(1);
        assertThat(tc.getSteps().get(0).getAction()).isEqualTo("Open login page");
        assertThat(tc.getSteps().get(0).getExpectedResult()).isEqualTo("Form visible");
        assertThat(tc.getSteps().get(0).getOrderIndex()).isEqualTo(1);

        assertThat(service.findById(tc.getId()).orElseThrow().getSteps()).hasSize(1);
    }

    @Test
    public void createTestCase_blankTitle_throws() {
        assertThatThrownBy(() ->
            service.createTestCase("  ", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "user"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("blank");
    }

    @Test
    public void createTestCase_titleTooLong_throws() {
        assertThatThrownBy(() ->
            service.createTestCase("x".repeat(501), TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "user"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("500");
    }

    @Test
    public void ui_newCasePage_renders(JenkinsRule j) throws Exception {
        String html = IOUtils.toString(
            new URL(j.getURL() + "jtm/testcases/newcase"), StandardCharsets.UTF_8);
        assertThat(html).contains("New Test Case");
        assertThat(html).contains("Test steps");
    }

    @Test
    public void ui_editTestCasePage_renders(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Edit Page TC", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "user");
        String html = IOUtils.toString(
            new URL(j.getURL() + "jtm/testcases/" + tc.getId() + "/edit"), StandardCharsets.UTF_8);
        assertThat(html).contains("Edit Test Case");
        assertThat(html).contains("Test steps");
    }

    /**
     * IDs must not be limited to {@code TC-\\d+}; otherwise detail/edit URLs 404 for API or imported cases.
     */
    @Test
    public void ui_testCaseIdWithSuffix_detailAndEdit_reachable(JenkinsRule j) throws Exception {
        service.createTestCaseWithFixedId(
            "TC-BETA-1",
            "Non-numeric id",
            TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM,
            "user");
        String base = j.getURL() + "jtm/testcases/TC-BETA-1";
        String detail = IOUtils.toString(new URL(base + "/"), StandardCharsets.UTF_8);
        assertThat(detail).contains("Non-numeric id");
        assertThat(detail).contains("/jtm/testcases/TC-BETA-1/delete");
        String edit = IOUtils.toString(new URL(base + "/edit"), StandardCharsets.UTF_8);
        assertThat(edit).contains("Edit Test Case");
    }

    @Test
    public void ui_apiDashboardSummary_returnsJson(JenkinsRule j) throws Exception {
        String json = IOUtils.toString(
            new URL(j.getURL() + "jtm/api/dashboard/summary"), StandardCharsets.UTF_8);
        assertThat(json).contains("\"statusCounts\"");
        assertThat(json).contains("\"passRate\"");
    }

    @Test
    public void api_testrunsCreateAlias_createsRun(JenkinsRule j) throws Exception {
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);

        String payload = "{"
            + "\"id\":\"RUN-API-0001\","
            + "\"name\":\"Alias API Run\","
            + "\"jobName\":\"api-job\","
            + "\"buildNumber\":42,"
            + "\"results\":[]"
            + "}";

        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/api/testruns/create"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.getCrumbRequestField(), issuer.getCrumb());
        req.setRequestBody(payload);

        WebResponse rsp = wc.loadWebResponse(req);
        assertThat(rsp.getStatusCode()).isEqualTo(201);
        assertThat(store.findRunById("RUN-API-0001")).isPresent();
    }

    @Test
    public void api_testrunsWithoutTrailingSlash_createsRun(JenkinsRule j) throws Exception {
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setRedirectEnabled(false);

        String payload = "{"
            + "\"id\":\"RUN-API-0002\","
            + "\"name\":\"No Slash API Run\","
            + "\"jobName\":\"api-job\","
            + "\"buildNumber\":43,"
            + "\"results\":[]"
            + "}";

        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/api/testruns"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.getCrumbRequestField(), issuer.getCrumb());
        req.setRequestBody(payload);

        WebResponse rsp = wc.loadWebResponse(req);
        assertThat(rsp.getStatusCode()).isEqualTo(201);
        assertThat(store.findRunById("RUN-API-0002")).isPresent();
    }

    @Test
    public void api_updateStatus_missingRequiredField_returns400(JenkinsRule j) throws Exception {
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);

        String payloadMissingStatus = "{"
            + "\"id\":\"TC-1234\""
            + "}";

        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/api/testcase/TC-1234/status"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.getCrumbRequestField(), issuer.getCrumb());
        req.setRequestBody(payloadMissingStatus);

        WebResponse rsp = wc.loadWebResponse(req);
        assertThat(rsp.getStatusCode()).isEqualTo(400);
        assertThat(rsp.getContentAsString()).contains("status");
    }

    @Test
    public void api_updateStatus_usesPathIdAndIgnoresClientUpdatedBy(JenkinsRule j) throws Exception {
        TestCase target = service.createTestCase("Status Target", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "u");
        TestCase other = service.createTestCase("Status Other", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "u");
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);

        String payload = "{\"status\":\"PASSED\",\"buildNumber\":7,\"updatedBy\":\"mallory\"}";
        WebRequest req = new WebRequest(
            new URL(j.getURL() + "jtm/api/testcase/" + target.getId() + "/status"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.getCrumbRequestField(), issuer.getCrumb());
        req.setRequestBody(payload);

        WebResponse rsp = wc.loadWebResponse(req);
        assertThat(rsp.getStatusCode()).isEqualTo(200);
        TestCase updated = service.findById(target.getId()).orElseThrow();
        assertThat(updated.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PASSED);
        assertThat(updated.getUpdatedBy()).isNotEqualTo("mallory");
        assertThat(updated.getLastRunBy()).isNotEqualTo("mallory");
        assertThat(service.findById(other.getId()).orElseThrow().getLastStatus())
            .isEqualTo(other.getLastStatus());
    }

    @Test
    public void api_updateStatus_bodyIdMismatch_returns400(JenkinsRule j) throws Exception {
        TestCase target = service.createTestCase("Mismatch Target", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "u");
        TestCase other = service.createTestCase("Mismatch Other", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "u");
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);

        String payload = "{\"id\":\"" + other.getId() + "\",\"status\":\"FAILED\"}";
        WebRequest req = new WebRequest(
            new URL(j.getURL() + "jtm/api/testcase/" + target.getId() + "/status"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.getCrumbRequestField(), issuer.getCrumb());
        req.setRequestBody(payload);

        WebResponse rsp = wc.loadWebResponse(req);
        assertThat(rsp.getStatusCode()).isEqualTo(400);
        assertThat(service.findById(other.getId()).orElseThrow().getLastStatus())
            .isEqualTo(other.getLastStatus());
        assertThat(service.findById(target.getId()).orElseThrow().getLastStatus())
            .isEqualTo(target.getLastStatus());
    }

    @Test
    public void api_testcaseUpdate_keepsFieldsMissingFromBody(JenkinsRule j) throws Exception {
        TestSuite suite = TestSuiteService.get().createSuite("Update Suite", null, "u");
        TestCase tc = service.createTestCase(
            "Partial Update", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        TestStep step = new TestStep();
        step.setOrderIndex(1);
        step.setAction("Open page");
        step.setExpectedResult("Page visible");
        service.updateTestCase(tc.getId(), tc.toBuilder()
            .risk(TestCase.Risk.HIGH)
            .lifecycleStatus(TestCase.LifecycleStatus.READY)
            .description("Original description")
            .steps(List.of(step))
            .tags(List.of("smoke"))
            .requirementId("REQ-1")
            .projectScope("ALPHA")
            .parentSuiteId(suite.getId())
            .build(), "u");

        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);

        WebRequest req = new WebRequest(
            new URL(j.getURL() + "jtm/api/testcase/" + tc.getId() + "/update"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.getCrumbRequestField(), issuer.getCrumb());
        req.setRequestBody("{\"title\":\"Renamed\",\"priority\":\"LOW\",\"risk\":null}");

        WebResponse rsp = wc.loadWebResponse(req);
        assertThat(rsp.getStatusCode()).isEqualTo(200);
        TestCase updated = service.findById(tc.getId()).orElseThrow();
        assertThat(updated.getTitle()).isEqualTo("Renamed");
        assertThat(updated.getPriority()).isEqualTo(TestCase.Priority.LOW);
        assertThat(updated.getType()).isEqualTo(TestCase.TestCaseType.AUTOMATED);
        assertThat(updated.getRisk()).isEqualTo(TestCase.Risk.HIGH);
        assertThat(updated.getLifecycleStatus()).isEqualTo(TestCase.LifecycleStatus.READY);
        assertThat(updated.getDescription()).isEqualTo("Original description");
        assertThat(updated.getSteps()).extracting(TestStep::getAction).containsExactly("Open page");
        assertThat(updated.getTags()).containsExactly("smoke");
        assertThat(updated.getRequirementId()).isEqualTo("REQ-1");
        assertThat(updated.getProjectScope()).isEqualTo("ALPHA");
        assertThat(updated.getParentSuiteId()).isEqualTo(suite.getId());
    }

    @Test
    public void ui_testCasesFilter_type_manual_onlyShowsManual(JenkinsRule j) throws Exception {
        service.createTestCase("Manual Only Case", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        service.createTestCase("Automated Should Be Hidden", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "u");

        String html = IOUtils.toString(
            new URL(j.getURL() + "jtm/testcases/?type=MANUAL"), StandardCharsets.UTF_8);

        assertThat(html).contains("Manual Only Case");
        assertThat(html).doesNotContain("Automated Should Be Hidden");
    }

    @Test
    public void ui_newRunPage_renders(JenkinsRule j) throws Exception {
        String html = IOUtils.toString(
            new URL(j.getURL() + "jtm/runs/newrun"), StandardCharsets.UTF_8);
        assertThat(html).contains("New Test Run");
        assertThat(html).contains("jtm/saverun");
    }

    @Test
    public void ui_saverun_createsRunAndRedirects(JenkinsRule j) throws Exception {
        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/saverun"), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        List<NameValuePair> pairs = new ArrayList<>();
        pairs.add(new NameValuePair("jobName", "ui-job"));
        pairs.add(new NameValuePair("buildNumber", "7"));
        pairs.add(new NameValuePair("name", "Manual smoke"));
        pairs.add(new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()));
        req.setRequestParameters(pairs);

        HtmlPage page = wc.getPage(req);
        assertThat(page.getUrl().toString()).contains("/jtm/runs/RUN-");

        TestRun run = store.findRecentRuns(1).get(0);
        assertThat(run.getJobName()).isEqualTo("ui-job");
        assertThat(run.getBuildNumber()).isEqualTo(7);
        assertThat(run.getName()).isEqualTo("Manual smoke");
        assertThat(run.getStatus()).isEqualTo(TestRun.RunStatus.PARTIAL);
    }

    @Test
    public void ui_newRunPage_pickerHidesCasesOfOtherProjects(JenkinsRule j) throws Exception {
        service.createTestCaseWithFixedId("TC-PA-1", "Alpha case", TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM, "u", "alpha");
        service.createTestCaseWithFixedId("TC-PB-1", "Beta case", TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM, "u", "beta");

        JenkinsRule.WebClient wc = j.createWebClient();
        HtmlPage page = wc.goTo("jtm/runs/newrun?project=alpha");
        wc.waitForBackgroundJavaScript(2000);

        HtmlElement alphaRow = pickerRow(page, "TC-PA-1");
        HtmlElement betaRow = pickerRow(page, "TC-PB-1");
        assertThat(alphaRow.getAttribute("data-jtm-project")).isEqualTo("alpha");
        assertThat(betaRow.getAttribute("data-jtm-project")).isEqualTo("beta");
        assertThat(alphaRow.isDisplayed()).isTrue();
        assertThat(betaRow.isDisplayed()).isFalse();

        HtmlSelect projectSel = page.getHtmlElementById("projectScope");
        projectSel.setSelectedAttribute("beta", true);
        wc.waitForBackgroundJavaScript(2000);
        assertThat(alphaRow.isDisplayed()).isFalse();
        assertThat(betaRow.isDisplayed()).isTrue();

        projectSel.setSelectedAttribute("", true);
        wc.waitForBackgroundJavaScript(2000);
        assertThat(alphaRow.isDisplayed()).isTrue();
        assertThat(betaRow.isDisplayed()).isTrue();
    }

    private static HtmlElement pickerRow(HtmlPage page, String testCaseId) {
        return page.<HtmlElement>getByXPath(
                "//label[contains(@class,'jtm-newrun-pick__row')][.//input[@value='" + testCaseId + "']]")
            .get(0);
    }

    @Test
    public void ui_saverun_dropsLinkedCasesOfOtherProjects(JenkinsRule j) throws Exception {
        service.createTestCaseWithFixedId("TC-SA-1", "Alpha case", TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM, "u", "alpha");
        service.createTestCaseWithFixedId("TC-SB-1", "Beta case", TestCase.TestCaseType.MANUAL,
            TestCase.Priority.MEDIUM, "u", "beta");

        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/saverun"), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        List<NameValuePair> pairs = new ArrayList<>();
        pairs.add(new NameValuePair("jobName", "ui-job"));
        pairs.add(new NameValuePair("projectScope", "alpha"));
        pairs.add(new NameValuePair("linkedTestCaseId", "TC-SA-1"));
        pairs.add(new NameValuePair("linkedTestCaseId", "TC-SB-1"));
        pairs.add(new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()));
        req.setRequestParameters(pairs);

        wc.getPage(req);

        TestRun run = store.findRecentRuns(1).get(0);
        assertThat(run.getProjectScope()).isEqualTo("alpha");
        assertThat(run.getLinkedTestCaseIds()).containsExactly("TC-SA-1");
    }

    @Test
    public void ui_runsDeleteBatch_deletesSelectedRuns(JenkinsRule j) throws Exception {
        TestRun run1 = runService.createAdHocRun("Delete batch 1", "manual", 1, "", "", List.of(), "u", "");
        TestRun run2 = runService.createAdHocRun("Delete batch 2", "manual", 2, "", "", List.of(), "u", "");

        CrumbIssuer issuer = j.jenkins.getCrumbIssuer();
        assertThat(issuer).isNotNull();
        JenkinsRule.WebClient wc = j.createWebClient();
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/runs/deleteBatch"), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.URL_ENCODED);
        List<NameValuePair> pairs = new ArrayList<>();
        pairs.add(new NameValuePair("runId", run1.getId()));
        pairs.add(new NameValuePair("runId", run2.getId()));
        pairs.add(new NameValuePair(issuer.getCrumbRequestField(), issuer.getCrumb()));
        req.setRequestParameters(pairs);

        HtmlPage page = wc.getPage(req);
        String redirected = page.getUrl().toString();
        assertThat(redirected).contains("/jtm/runs/");
        assertThat(redirected).contains("bulkDeleted=2");
        assertThat(redirected).contains("bulkFailed=0");
        assertThat(store.findRunById(run1.getId())).isEmpty();
        assertThat(store.findRunById(run2.getId())).isEmpty();
    }

    @Test
    public void runStatus_recalculatesToPassed_whenAllLinkedCasesPassed() {
        TestCase tc1 = service.createTestCase("RunStatus tc1", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestCase tc2 = service.createTestCase("RunStatus tc2", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestRun run = runService.createAdHocRun(
            "Status recalc run", "manual", 7, "", "", List.of(tc1.getId(), tc2.getId()), "u", "");

        runService.addResult(run.getId(), new TestCaseResult(tc1.getId(), TestCaseResult.TestResultStatus.PASSED, 10L), false);
        runService.addResult(run.getId(), new TestCaseResult(tc2.getId(), TestCaseResult.TestResultStatus.PASSED, 10L), false);

        TestRun reloaded = store.findRunById(run.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(TestRun.RunStatus.PASSED);
    }

    @Test
    public void addResult_syncsRunBuildNumberAndFlakyIncrease() {
        TestCase tc = service.createTestCase("Sync build tc", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        TestRun run = runService.createAdHocRun(
            "Sync build run", "manual", 7, "", "", List.of(tc.getId()), "u", "");

        runService.addResult(run.getId(), new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.PASSED, 10L), true);
        runService.addResult(run.getId(), new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.FAILED, 10L), true);

        TestCase synced = service.findById(tc.getId()).orElseThrow();
        assertThat(synced.getLastBuildNumber()).isEqualTo(7);
        assertThat(synced.getFlakyScore()).isEqualTo(8);
    }

    @Test
    public void findById_existing() {
        TestCase tc = service.createTestCase("Find Me", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "user");
        assertThat(service.findById(tc.getId()))
            .isPresent().get()
            .extracting(TestCase::getTitle)
            .isEqualTo("Find Me");
    }

    @Test
    public void findById_notFound_returnsEmpty() {
        assertThat(service.findById("TC-XXXX")).isEmpty();
    }

    @Test
    public void findPaginated_statusFilter() {
        for (int i = 0; i < 3; i++) {
            TestCase tc = service.createTestCase("Pass " + i, TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
            service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "ci", i + 1, 0);
        }
        for (int i = 0; i < 2; i++) {
            TestCase tc = service.createTestCase("Fail " + i, TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
            service.updateStatus(tc.getId(), TestCase.TestCaseStatus.FAILED, "ci", i + 1, 0);
        }

        TestCaseService.PagedResult<TestCase> result =
            service.findPaginated(0, 50, "FAILED", null, null, null);

        assertThat(result.getTotalCount()).isGreaterThanOrEqualTo(2);
        assertThat(result.getItems())
            .allMatch(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.FAILED);
    }

    @Test
    public void findPaginated_typeFilter() {
        service.createTestCase("Auto Test",   TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        service.createTestCase("Manual Test", TestCase.TestCaseType.MANUAL,    TestCase.Priority.HIGH, "u");

        TestCaseService.PagedResult<TestCase> result =
            service.findPaginated(0, 50, null, "AUTOMATED", null, null);

        assertThat(result.getItems())
            .allMatch(tc -> tc.getType() == TestCase.TestCaseType.AUTOMATED);
    }

    @Test
    public void findPaginated_suiteFilter() {
        TestSuite suite = TestSuiteService.get().createSuite("Parent", null, "u");
        TestCase inSuite = service.createTestCase("In Suite", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        service.updateTestCase(inSuite.getId(),
            inSuite.toBuilder().parentSuiteId(suite.getId()).build(), "u");
        service.createTestCase("No Suite", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");

        TestCaseService.PagedResult<TestCase> result =
            service.findPaginated(0, 50, null, null, suite.getId(), null);

        assertThat(result.getTotalCount()).isEqualTo(1);
        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getParentSuiteId()).isEqualTo(suite.getId());
    }

    @Test
    public void findPaginated_suiteFilter_includesAssignedTestCases() {
        TestSuite suite = TestSuiteService.get().createSuite("Assigned", null, "u");
        TestCase assigned = service.createTestCase("Assigned", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        service.createTestCase("Unassigned", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        TestSuiteService.get().assignTestCase(suite.getId(), assigned.getId(), "u");

        TestCaseService.PagedResult<TestCase> result =
            service.findPaginated(0, 50, null, null, suite.getId(), null);

        assertThat(result.getTotalCount()).isEqualTo(1);
        assertThat(result.getItems()).extracting(TestCase::getId).containsExactly(assigned.getId());
    }

    @Test
    public void createTestCaseWithFixedId_success() {
        TestCase tc = service.createTestCaseWithFixedId(
            "TC-4242",
            "External id",
            TestCase.TestCaseType.AUTOMATED,
            TestCase.Priority.HIGH,
            "ci");

        assertThat(tc.getId()).isEqualTo("TC-4242");
        assertThat(service.findById("TC-4242")).isPresent();
    }

    @Test
    public void updateTestCaseContent_preservesLastStatus_addsSteps() {
        TestCase tc = service.createTestCase(
            "With steps", TestCase.TestCaseType.MANUAL, TestCase.Priority.MEDIUM, "u");
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "ci", 1, 0);

        List<TestStep> steps = List.of(
            new TestStep(1, "Open login", "Form visible"),
            new TestStep(2, "Submit", "Redirect"));

        TestCase updated = service.updateTestCaseContent(
            tc.getId(),
            "With steps v2",
            "Desc",
            "Pre",
            "Overall ok",
            steps,
            TestCase.TestCaseType.MANUAL,
            TestCase.Priority.HIGH,
            TestCase.Risk.LOW,
            TestCase.LifecycleStatus.READY,
            List.of("smoke"),
            "REQ-1",
            "JIRA-9",
            "ProjA",
            "editor");

        assertThat(updated.getTitle()).isEqualTo("With steps v2");
        assertThat(updated.getSteps()).hasSize(2);
        assertThat(updated.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PASSED);
        assertThat(updated.getPriority()).isEqualTo(TestCase.Priority.HIGH);
        assertThat(updated.getTags()).containsExactly("smoke");
    }

    @Test
    public void createTestCaseWithFixedId_duplicate_throws() {
        service.createTestCaseWithFixedId(
            "TC-9191", "First", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "u");
        assertThatThrownBy(() ->
            service.createTestCaseWithFixedId(
                "TC-9191", "Second", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "u"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("already exists");
    }

    @Test
    public void deleteTestCase_removesFromStore() {
        TestCase tc = service.createTestCase("Delete Me", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "user");
        service.deleteTestCase(tc.getId(), "admin");
        assertThat(service.findById(tc.getId())).isEmpty();
    }

    // ── Status & Flaky Detection ──────────────────────────────────────────────

    @Test
    public void updateStatus_sameStatus_noFlakyIncrease() {
        TestCase tc = service.createTestCase("Stable", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "ci", 1, 8);
        TestCase tc2 = service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "ci", 2, 8);

        assertThat(tc2.getFlakyScore()).isEqualTo(0);
        assertThat(tc2.isFlaky()).isFalse();
    }

    @Test
    public void updateStatus_statusFlip_increasesFlakyScore() {
        TestCase tc = service.createTestCase("Flaky TC", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        // PENDING→PASSED: no flip (first run doesn't count as flip)
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "ci", 1, 8);
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.FAILED, "ci", 2, 8); // +8
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "ci", 3, 8); // +8
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.FAILED, "ci", 4, 8); // +8
        service.updateStatus(tc.getId(), TestCase.TestCaseStatus.PASSED, "ci", 5, 8); // +8
        TestCase result = service.updateStatus(tc.getId(), TestCase.TestCaseStatus.FAILED, "ci", 6, 8); // +8

        assertThat(result.getFlakyScore()).isEqualTo(40);
        assertThat(result.isFlaky()).isTrue();
    }

    @Test
    public void flakyScore_cappedAt100() {
        TestCase tc = service.createTestCase("Very Flaky", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "u");
        // Alternate 15 times — 14 flips × 8 = 112, capped at 100
        TestCase.TestCaseStatus[] statuses = new TestCase.TestCaseStatus[15];
        for (int i = 0; i < statuses.length; i++) {
            statuses[i] = (i % 2 == 0) ? TestCase.TestCaseStatus.PASSED : TestCase.TestCaseStatus.FAILED;
        }
        for (int i = 0; i < statuses.length; i++) {
            tc = service.updateStatus(tc.getId(), statuses[i], "ci", i + 1, 8);
        }
        assertThat(tc.getFlakyScore()).isLessThanOrEqualTo(100);
    }

    // ── Quality Gate ──────────────────────────────────────────────────────────

    @Test
    public void qualityGate_passRate_above_threshold_passes() {
        TestRun run = makeRun(9, 1, 0, 0); // 90%
        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 80.0, -1, false, false);

        assertThat(result.isPassed()).isTrue();
        assertThat(result.getViolations()).isEmpty();
    }

    @Test
    public void qualityGate_passRate_below_threshold_fails() {
        TestRun run = makeRun(7, 3, 0, 0); // 70%
        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 80.0, -1, false, false);

        assertThat(result.isPassed()).isFalse();
        assertThat(result.getViolations()).isNotEmpty();
        assertThat(result.getViolations().get(0)).contains("70");
    }

    @Test
    public void qualityGate_maxFailures_exceeded_fails() {
        TestRun run = makeRun(8, 3, 0, 0);
        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 50.0, 2, false, false);

        assertThat(result.isPassed()).isFalse();
        assertThat(result.getViolations()).anyMatch(v -> v.contains("3"));
    }

    @Test
    public void qualityGate_blockOnBlocked_true_fails() {
        TestRun run = makeRun(9, 0, 1, 0);
        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 90.0, -1, true, false);

        assertThat(result.isPassed()).isFalse();
        assertThat(result.getViolations()).anyMatch(v -> v.toLowerCase().contains("blocked"));
    }

    @Test
    public void qualityGate_blockOnBlocked_false_warns() {
        TestRun run = makeRun(9, 0, 1, 0);
        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 80.0, -1, false, false);

        assertThat(result.isPassed()).isTrue();
        assertThat(result.getWarnings()).anyMatch(w -> w.toLowerCase().contains("blocked"));
    }

    // ── Pipeline Step Integration ─────────────────────────────────────────────

    @Test
    public void pipelineStep_publishJTMResults_publishesRun(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Pipeline publish", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-publish-results");
        String json = "{\"results\":[{\"testCaseId\":\"" + tc.getId()
            + "\",\"status\":\"PASSED\"}]}";
        job.setDefinition(new CpsFlowDefinition(
            "node { writeFile file: 'results.json', text: '" + json
                + "'; publishJTMResults resultsFile: 'results.json' }", true));

        WorkflowRun run = j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        j.assertLogContains("[JTM] publishJTMResults", run);
        j.assertLogContains("Published 1 results", run);
        assertThat(service.getByIdOrThrow(tc.getId()).getLastStatus())
            .isEqualTo(TestCase.TestCaseStatus.PASSED);
    }

    private TestRun publishAndGetRun(JenkinsRule j, String jobName, String json, String stepArgs)
            throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class, jobName);
        job.setDefinition(new CpsFlowDefinition(
            "node { writeFile file: 'results.json', text: '" + json
                + "'; publishJTMResults resultsFile: 'results.json'" + stepArgs + " }", true));
        WorkflowRun build = j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        String runId = build.getAction(io.jenkins.plugins.jtm.pipeline.JtmPublishedRunAction.class)
            .getLastPublishedRunId();
        return runService.getByIdOrThrow(runId);
    }

    @Test
    public void pipelineStep_publishJTMResults_projectScopeParameter_setsRunAndCreatedCaseProject(JenkinsRule j)
            throws Exception {
        String json = "{\"projectScope\":\"FromFile\",\"results\":[{\"testCaseId\":\"TC-9101\",\"status\":\"PASSED\"}]}";
        TestRun run = publishAndGetRun(j, "jtm-publish-project-param", json,
            ", projectScope: ' Webshop ', createMissingTestCases: true");

        assertThat(run.getProjectScope()).isEqualTo("Webshop");
        assertThat(service.getByIdOrThrow("TC-9101").getProjectScope()).isEqualTo("Webshop");
        assertThat(JtmStore.get().countRunsForProject("Webshop")).isEqualTo(1L);
    }

    @Test
    public void pipelineStep_publishJTMResults_projectScopeFromResultsFile(JenkinsRule j) throws Exception {
        String json = "{\"projectScope\":\"Billing\",\"results\":[{\"testCaseId\":\"TC-9102\",\"status\":\"FAILED\"}]}";
        TestRun run = publishAndGetRun(j, "jtm-publish-project-file", json, "");

        assertThat(run.getProjectScope()).isEqualTo("Billing");
    }

    @Test
    public void pipelineStep_publishJTMResults_projectScopeTakenFromTestCases(JenkinsRule j) throws Exception {
        TestCase a = service.createTestCase("Proj A", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "user", "Shop");
        TestCase b = service.createTestCase("Proj B", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "user", "Shop");
        TestCase none = service.createTestCase(
            "No project", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        String json = "{\"results\":["
            + "{\"testCaseId\":\"" + a.getId() + "\",\"status\":\"PASSED\"},"
            + "{\"testCaseId\":\"" + b.getId() + "\",\"status\":\"PASSED\"},"
            + "{\"testCaseId\":\"" + none.getId() + "\",\"status\":\"PASSED\"}]}";
        TestRun run = publishAndGetRun(j, "jtm-publish-project-infer", json, "");

        assertThat(run.getProjectScope()).isEqualTo("Shop");
    }

    @Test
    public void pipelineStep_publishJTMResults_testCasesOfDifferentProjects_leaveRunWithoutProject(JenkinsRule j)
            throws Exception {
        TestCase a = service.createTestCase("Mixed A", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "user", "Shop");
        TestCase b = service.createTestCase("Mixed B", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "user", "Billing");
        String json = "{\"results\":["
            + "{\"testCaseId\":\"" + a.getId() + "\",\"status\":\"PASSED\"},"
            + "{\"testCaseId\":\"" + b.getId() + "\",\"status\":\"PASSED\"}]}";
        TestRun run = publishAndGetRun(j, "jtm-publish-project-mixed", json, "");

        assertThat(run.getProjectScope()).isEmpty();
    }

    @Test
    public void pipelineStep_publishJTMResults_turkishLocale_parsesLowercaseStatus(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Turkish publish", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-publish-tr");
        String json = "{\"results\":[{\"testCaseId\":\"" + tc.getId()
            + "\",\"status\":\"skipped\"}]}";
        job.setDefinition(new CpsFlowDefinition(
            "node { writeFile file: 'results.json', text: '" + json
                + "'; publishJTMResults resultsFile: 'results.json' }", true));

        Locale previous = Locale.getDefault();
        WorkflowRun run;
        try {
            // In the Turkish locale "skipped".toUpperCase() is "SKİPPED" (dotted capital I).
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            run = j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        } finally {
            Locale.setDefault(previous);
        }
        j.assertLogNotContains("Unknown status", run);
        assertThat(service.getByIdOrThrow(tc.getId()).getLastStatus())
            .isEqualTo(TestCase.TestCaseStatus.SKIPPED);
    }

    @Test
    public void pipelineStep_publishJTMResults_unknownFields_areIgnored(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Unknown fields", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-publish-unknown-fields");
        String json = "{\"generator\":\"custom\",\"results\":[{\"testCaseId\":\"" + tc.getId()
            + "\",\"status\":\"PASSED\",\"retries\":2}]}";
        job.setDefinition(new CpsFlowDefinition(
            "node { writeFile file: 'results.json', text: '" + json
                + "'; publishJTMResults resultsFile: 'results.json', failOnParseError: true }", true));

        WorkflowRun run = j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        j.assertLogContains("Published 1 results", run);
        assertThat(service.getByIdOrThrow(tc.getId()).getLastStatus())
            .isEqualTo(TestCase.TestCaseStatus.PASSED);
    }

    @Test
    public void pipelineStep_publishJTMResults_missingFile_failsWithoutStackTrace(JenkinsRule j) throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-publish-missing");
        job.setDefinition(new CpsFlowDefinition(
            "node { publishJTMResults resultsFile: 'nope.json', failOnParseError: true }", true));

        WorkflowRun run = j.assertBuildStatus(Result.FAILURE, job.scheduleBuild2(0));
        j.assertLogContains("Results file not found: nope.json", run);
        j.assertLogNotContains("java.lang.RuntimeException", run);
        j.assertLogNotContains("\tat ", run);
    }

    @Test
    public void pipelineStep_updateTestCase_unknownCase_failsWithoutStackTrace(JenkinsRule j) throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-update-missing");
        job.setDefinition(new CpsFlowDefinition(
            "node { updateTestCase testCaseId: 'TC-NOPE', status: 'PASSED', failOnNotFound: true }", true));

        WorkflowRun run = j.assertBuildStatus(Result.FAILURE, job.scheduleBuild2(0));
        j.assertLogContains("TestCase not found: TC-NOPE", run);
        j.assertLogNotContains("java.lang.RuntimeException", run);
        j.assertLogNotContains("\tat ", run);
    }

    @Test
    public void pipelineStep_updateTestCase_passed(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Pipeline Test", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");

        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-update-test");
        job.setDefinition(new CpsFlowDefinition(
            "node { updateTestCase testCaseId: '" + tc.getId() + "', status: 'PASSED' }", true));

        WorkflowRun run = j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        j.assertLogContains("[JTM]", run);
        j.assertLogContains("PASSED", run);

        TestCase updated = service.getByIdOrThrow(tc.getId());
        assertThat(updated.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PASSED);
        assertThat(updated.getVersion()).isEqualTo(2);
    }

    @Test
    public void pipelineStep_updateTestCase_logsDuration(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Pipeline Duration", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");

        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-update-duration");
        job.setDefinition(new CpsFlowDefinition(
            "node { updateTestCase testCaseId: '" + tc.getId() + "', status: 'PASSED', durationMs: 1234 }",
            true));

        WorkflowRun run = j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        j.assertLogContains("Duration: 1234ms", run);
    }

    @Test
    public void pipelineStep_updateTestCase_lowercaseStatus(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Pipeline Lowercase", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");

        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-update-lowercase");
        job.setDefinition(new CpsFlowDefinition(
            "node { updateTestCase testCaseId: '" + tc.getId() + "', status: 'failed' }", true));

        j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        assertThat(service.getByIdOrThrow(tc.getId()).getLastStatus())
            .isEqualTo(TestCase.TestCaseStatus.FAILED);
    }

    @Test
    public void pipelineStep_invalidStatus_fails(JenkinsRule j) throws Exception {
        TestCase tc = service.createTestCase(
            "Bad Status", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");

        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-bad-status");
        job.setDefinition(new CpsFlowDefinition(
            "node { updateTestCase testCaseId: '" + tc.getId() + "', status: 'INVALID' }", true));

        j.assertBuildStatus(Result.FAILURE, job.scheduleBuild2(0));
    }

    @Test
    public void pipelineStep_notFound_noFail_continues(JenkinsRule j) throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-notfound");
        job.setDefinition(new CpsFlowDefinition(
            "node { updateTestCase testCaseId: 'TC-9999', status: 'PASSED', failOnNotFound: false }", true));

        j.assertBuildStatusSuccess(job.scheduleBuild2(0));
    }

    // ── Audit ─────────────────────────────────────────────────────────────────

    @Test
    public void audit_unlinkAndDeleteRun_useOwnActions(JenkinsRule j) throws Exception {
        TestRun run = makeRun(1, 0, 0, 0);
        runService.removeLinkedTestCase(run.getId(), "TC-MOCK-PASSED-0", "alice");
        runService.deleteRun(run.getId(), "alice");

        List<JsonNode> entries = awaitAuditEntries(j, run.getId(), 2);
        assertThat(entries).anySatisfy(e -> {
            assertThat(e.path("action").asText()).isEqualTo("TEST_RUN_UPDATED");
            assertThat(e.path("details").asText()).contains("Unlinked");
        });
        assertThat(entries).anySatisfy(e -> {
            assertThat(e.path("action").asText()).isEqualTo("TEST_RUN_DELETED");
            assertThat(e.path("details").asText()).contains("Deleted test run");
        });
        assertThat(entries).noneMatch(e -> "TEST_RUN_FINISHED".equals(e.path("action").asText()));
    }

    /** Audit entries are written asynchronously; waits until {@code expected} entries for the entity exist. */
    private static List<JsonNode> awaitAuditEntries(JenkinsRule j, String entityId, int expected) throws Exception {
        Path auditDir = j.jenkins.getRootDir().toPath().resolve("jtm").resolve("audit");
        ObjectMapper json = new ObjectMapper();
        List<JsonNode> found = new ArrayList<>();
        for (int attempt = 0; attempt < 100; attempt++) {
            found.clear();
            if (Files.isDirectory(auditDir)) {
                List<Path> files;
                try (Stream<Path> walk = Files.walk(auditDir)) {
                    files = walk.filter(Files::isRegularFile).collect(Collectors.toList());
                }
                for (Path f : files) {
                    try (MappingIterator<JsonNode> it = json.readerFor(JsonNode.class).readValues(f.toFile())) {
                        while (it.hasNextValue()) {
                            JsonNode e = it.nextValue();
                            if (entityId.equals(e.path("entityId").asText())) {
                                found.add(e);
                            }
                        }
                    } catch (java.io.IOException partiallyWritten) {
                        // the writer is still appending; read again on the next attempt
                    }
                }
            }
            if (found.size() >= expected) {
                return found;
            }
            Thread.sleep(100);
        }
        return found;
    }

    // ── Helpers — deliberately named makeRun / addRun to avoid ambiguity ──────

    /** Creates a finished TestRun with the given result distribution. */
    private TestRun makeRun(int passed, int failed, int blocked, int skipped) {
        TestRun run = new TestRun(store.generateRunId(), "test-job", 1);
        addRunResults(run, passed,  TestCaseResult.TestResultStatus.PASSED);
        addRunResults(run, failed,  TestCaseResult.TestResultStatus.FAILED);
        addRunResults(run, blocked, TestCaseResult.TestResultStatus.BLOCKED);
        addRunResults(run, skipped, TestCaseResult.TestResultStatus.SKIPPED);
        run.finish();
        store.saveRun(run);
        return run;
    }

    private void addRunResults(TestRun run, int count, TestCaseResult.TestResultStatus status) {
        for (int i = 0; i < count; i++) {
            run.addResult(new TestCaseResult("TC-MOCK-" + status.name() + "-" + i, status, 100L));
        }
    }
}
