package io.jenkins.plugins.jtm;

import hudson.model.ParametersDefinitionProperty;
import hudson.model.Result;
import hudson.model.StringParameterDefinition;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.QualityGateService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Quality gate evaluation (critical failures, flaky warning, persistence) and the
 * {@code enforceQualityGate} pipeline step.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmQualityGateTest {

    private JtmStore store;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        store = JtmStore.get();
    }

    // ── QualityGateService ────────────────────────────────────────────────────

    @Test
    public void blockOnCritical_failedCriticalCase_failsGate() {
        TestCase critical = saveCase(TestCase.Priority.CRITICAL, 0);
        TestRun run = saveRun(
            result(critical.getId(), TestCaseResult.TestResultStatus.FAILED),
            result(newId(), TestCaseResult.TestResultStatus.PASSED));

        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 0.0, -1, false, true);

        assertThat(result.isPassed()).isFalse();
        assertThat(result.getViolations())
            .anySatisfy(v -> assertThat(v).startsWith("Critical test(s) failed")
                .contains(critical.getId()).contains(critical.getTitle()));
    }

    @Test
    public void blockOnCritical_disabled_ignoresFailedCriticalCase() {
        TestCase critical = saveCase(TestCase.Priority.CRITICAL, 0);
        TestRun run = saveRun(result(critical.getId(), TestCaseResult.TestResultStatus.FAILED));

        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 0.0, -1, false, false);

        assertThat(result.isPassed()).isTrue();
        assertThat(result.getViolations()).isEmpty();
    }

    @Test
    public void blockOnCritical_failedNonCriticalOrPassedCritical_passesGate() {
        TestCase critical = saveCase(TestCase.Priority.CRITICAL, 0);
        TestCase high = saveCase(TestCase.Priority.HIGH, 0);
        TestRun run = saveRun(
            result(critical.getId(), TestCaseResult.TestResultStatus.PASSED),
            result(high.getId(), TestCaseResult.TestResultStatus.FAILED));

        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 0.0, -1, false, true);

        assertThat(result.isPassed()).isTrue();
        assertThat(result.getViolations()).noneMatch(v -> v.startsWith("Critical"));
    }

    @Test
    public void flakyCaseInRun_addsWarningButPasses() {
        TestCase flaky = saveCase(TestCase.Priority.MEDIUM, 60);
        TestRun run = saveRun(result(flaky.getId(), TestCaseResult.TestResultStatus.PASSED));

        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluateRun(run, 90.0, -1, false, true);

        assertThat(result.isPassed()).isTrue();
        assertThat(result.getWarnings()).anyMatch(w -> w.contains("flaky test(s) detected"));
    }

    @Test
    public void evaluate_persistsResultOnStoredRun() {
        TestRun run = saveRun(
            result(newId(), TestCaseResult.TestResultStatus.PASSED),
            result(newId(), TestCaseResult.TestResultStatus.FAILED));

        QualityGateService.QualityGateResult result =
            QualityGateService.get().evaluate(run.getId(), 80.0, 0, false, false);

        assertThat(result.isPassed()).isFalse();
        assertThat(result.getRunId()).isEqualTo(run.getId());
        assertThat(result.getFailedCount()).isEqualTo(1);
        assertThat(result.getViolations()).hasSize(2);
        assertThat(result.getSummary()).startsWith("FAILED");

        TestRun stored = store.findRunById(run.getId()).orElseThrow();
        assertThat(stored.getQualityGatePassed()).isFalse();
        assertThat(stored.getQualityGateDetails())
            .contains("QUALITY GATE FAILED")
            .contains("Violations:");
    }

    @Test
    public void evaluate_unknownRun_throws() {
        assertThatThrownBy(() -> QualityGateService.get().evaluate("RUN-DOES-NOT-EXIST", 90.0, -1, false, false))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("RUN-DOES-NOT-EXIST");
    }

    // ── enforceQualityGate pipeline step ──────────────────────────────────────

    @Test
    public void step_passingRun_buildSucceeds(JenkinsRule j) throws Exception {
        TestRun run = saveRun(result(newId(), TestCaseResult.TestResultStatus.PASSED));
        WorkflowRun b = j.assertBuildStatusSuccess(
            pipeline(j, "gate-pass", "enforceQualityGate runId: '" + run.getId() + "', minPassRate: 90")
                .scheduleBuild2(0));

        j.assertLogContains("[JTM] enforceQualityGate Evaluating run: " + run.getId(), b);
        j.assertLogContains("QUALITY GATE PASSED", b);
        assertThat(store.findRunById(run.getId()).orElseThrow().getQualityGatePassed()).isTrue();
    }

    @Test
    public void step_failingRun_failsBuild(JenkinsRule j) throws Exception {
        TestRun run = saveRun(
            result(newId(), TestCaseResult.TestResultStatus.PASSED),
            result(newId(), TestCaseResult.TestResultStatus.FAILED));
        WorkflowRun b = j.assertBuildStatus(Result.FAILURE,
            pipeline(j, "gate-fail", "enforceQualityGate runId: '" + run.getId() + "', minPassRate: 90")
                .scheduleBuild2(0));

        j.assertLogContains("QUALITY GATE FAILED", b);
        j.assertLogContains("VIOLATION: Pass rate 50.0%", b);
        j.assertLogContains("Quality Gate FAILED", b);
        // a failed gate is an expected outcome, not a crash: no exception class or stack trace
        j.assertLogNotContains("java.lang.RuntimeException", b);
        j.assertLogNotContains("\tat ", b);
    }

    @Test
    public void step_unknownRun_abortsWithoutStackTrace(JenkinsRule j) throws Exception {
        WorkflowRun b = j.assertBuildStatus(Result.FAILURE,
            pipeline(j, "gate-unknown", "enforceQualityGate runId: 'RUN-DOES-NOT-EXIST'")
                .scheduleBuild2(0));

        j.assertLogContains("TestRun not found: RUN-DOES-NOT-EXIST", b);
        j.assertLogNotContains("java.lang.IllegalArgumentException", b);
        j.assertLogNotContains("\tat ", b);
    }

    @Test
    public void step_failingRun_dashboardLinkPointsToRunPage(JenkinsRule j) throws Exception {
        TestRun run = saveRun(result(newId(), TestCaseResult.TestResultStatus.FAILED));
        WorkflowRun b = j.assertBuildStatus(Result.FAILURE,
            pipeline(j, "gate-link", "enforceQualityGate runId: '" + run.getId() + "', minPassRate: 90")
                .scheduleBuild2(0));

        String runPath = "jtm/runs/" + run.getId() + "/";
        j.assertLogContains("See JTM dashboard for details: " + j.getURL() + runPath, b);
        j.assertLogNotContains("job/gate-link/1/jtm/runs/", b);
        // the linked page must exist (no 404)
        j.createWebClient().goTo(runPath);
    }

    @Test
    public void numbers_useDotIndependentOfDefaultLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            TestRun run = saveRun(
                result(newId(), TestCaseResult.TestResultStatus.PASSED),
                result(newId(), TestCaseResult.TestResultStatus.FAILED));

            QualityGateService.QualityGateResult result =
                QualityGateService.get().evaluateRun(run, 95.0, -1, false, false);

            assertThat(result.getSummary()).contains("passRate=50.0%");
            assertThat(result.getViolations())
                .contains("Pass rate 50.0% is below minimum requirement of 95.0%");
            assertThat(store.findRunById(run.getId()).orElseThrow().getQualityGateDetails())
                .contains("Pass Rate: 50.0%");
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void step_failingRun_blockOnFailureFalse_buildSucceeds(JenkinsRule j) throws Exception {
        TestRun run = saveRun(result(newId(), TestCaseResult.TestResultStatus.FAILED));
        WorkflowRun b = j.assertBuildStatusSuccess(
            pipeline(j, "gate-report-only", "def ok = enforceQualityGate runId: '" + run.getId()
                + "', minPassRate: 90, blockOnFailure: false\necho \"gate=${ok}\"")
                .scheduleBuild2(0));

        j.assertLogContains("QUALITY GATE FAILED", b);
        j.assertLogContains("gate=false", b);
    }

    @Test
    public void step_runIdFromJtmRunIdBuildEnvironment(JenkinsRule j) throws Exception {
        TestRun run = saveRun(result(newId(), TestCaseResult.TestResultStatus.PASSED));
        WorkflowJob job = pipeline(j, "gate-env", "enforceQualityGate minPassRate: 50");
        job.addProperty(new ParametersDefinitionProperty(
            new StringParameterDefinition("JTM_RUN_ID", run.getId())));
        WorkflowRun b = j.assertBuildStatusSuccess(job.scheduleBuild2(0));

        j.assertLogContains("Evaluating run: " + run.getId(), b);
    }

    @Test
    public void step_unknownRunId_failsBuild(JenkinsRule j) throws Exception {
        WorkflowRun b = j.assertBuildStatus(Result.FAILURE,
            pipeline(j, "gate-unknown", "enforceQualityGate runId: 'RUN-UNKNOWN-42'").scheduleBuild2(0));

        j.assertLogContains("TestRun not found: RUN-UNKNOWN-42", b);
    }

    @Test
    public void step_withoutAnyRunId_failsBuild(JenkinsRule j) throws Exception {
        WorkflowRun b = j.assertBuildStatus(Result.FAILURE,
            pipeline(j, "gate-no-id", "enforceQualityGate minPassRate: 50").scheduleBuild2(0));

        j.assertLogContains("No JTM run id found for this build", b);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static WorkflowJob pipeline(JenkinsRule j, String name, String script) throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class, name);
        job.setDefinition(new CpsFlowDefinition(script, true));
        return job;
    }

    private String newId() {
        return store.generateTestCaseId();
    }

    private TestCase saveCase(TestCase.Priority priority, int flakyScore) {
        String id = newId();
        return store.saveTestCase(TestCase.builder()
            .id(id).title("Gate case " + id).priority(priority).flakyScore(flakyScore).build());
    }

    private static TestCaseResult result(String id, TestCaseResult.TestResultStatus status) {
        return new TestCaseResult(id, status, 10L);
    }

    private TestRun saveRun(TestCaseResult... results) {
        TestRun run = new TestRun(store.generateRunId(), "gate-job", 1);
        for (TestCaseResult r : results) {
            run.addResult(r);
        }
        run.finish();
        store.saveRun(run);
        return run;
    }
}
