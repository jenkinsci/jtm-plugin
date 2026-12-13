package io.jenkins.plugins.jtm.core.domain;

import io.jenkins.plugins.jtm.core.domain.TestCaseResult.TestResultStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestRunTest {

    private static TestRun run() {
        return new TestRun("RUN-1", "my-job", 7);
    }

    private static TestCaseResult result(String id, TestResultStatus status) {
        return new TestCaseResult(id, status, 10L);
    }

    @Test
    public void constructor_setsDefaults() {
        TestRun r = run();
        assertThat(r.getId()).isEqualTo("RUN-1");
        assertThat(r.getJobName()).isEqualTo("my-job");
        assertThat(r.getBuildNumber()).isEqualTo(7);
        assertThat(r.getName()).isEqualTo("my-job #7");
        assertThat(r.getStatus()).isEqualTo(TestRun.RunStatus.RUNNING);
        assertThat(r.getProjectScope()).isEmpty();
        assertThat(r.getStartedAt()).isNotNull();
        assertThat(r.getResults()).isEmpty();
        assertThat(r.getLinkedTestCaseIds()).isEmpty();
        assertThat(r.getLinkedTestCaseCount()).isZero();
    }

    @Test
    public void constructor_rejectsNullIdOrJob() {
        assertThatThrownBy(() -> new TestRun(null, "job", 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new TestRun("id", null, 1)).isInstanceOf(NullPointerException.class);
    }

    @Test
    public void finish_allPassed_isPassed() {
        TestRun r = run();
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.SKIPPED));
        r.finish();
        assertThat(r.getStatus()).isEqualTo(TestRun.RunStatus.PASSED);
        assertThat(r.getFinishedAt()).isNotNull();
    }

    @Test
    public void finish_onlyFalsePositive_isPassed() {
        TestRun r = run();
        r.addResult(result("A", TestResultStatus.FALSE_POSITIVE));
        r.finish();
        assertThat(r.getStatus()).isEqualTo(TestRun.RunStatus.PASSED);
    }

    @Test
    public void finish_anyFailure_isFailed() {
        TestRun r = run();
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.FAILED));
        r.finish();
        assertThat(r.getStatus()).isEqualTo(TestRun.RunStatus.FAILED);
    }

    @Test
    public void finish_anyBlocked_isFailed() {
        TestRun r = run();
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.BLOCKED));
        r.finish();
        assertThat(r.getStatus()).isEqualTo(TestRun.RunStatus.FAILED);
    }

    @Test
    public void finish_noPassedResults_isFailed() {
        TestRun r = run();
        r.finish();
        assertThat(r.getStatus()).isEqualTo(TestRun.RunStatus.FAILED);

        TestRun skippedOnly = run();
        skippedOnly.addResult(result("A", TestResultStatus.SKIPPED));
        skippedOnly.finish();
        assertThat(skippedOnly.getStatus()).isEqualTo(TestRun.RunStatus.FAILED);
    }

    @Test
    public void passRate_withoutResults_isZero() {
        assertThat(run().getPassRate()).isEqualTo(0.0);
        assertThat(run().getPassRateLabel()).isEqualTo("0.0");
    }

    @Test
    public void passRate_countsPassedAndFalsePositive() {
        TestRun r = run();
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.FALSE_POSITIVE));
        r.addResult(result("C", TestResultStatus.FAILED));
        assertThat(r.getPassRate()).isCloseTo(66.666, org.assertj.core.data.Offset.offset(0.01));
        assertThat(r.getPassRateLabel()).isEqualTo("66.7");
    }

    @Test
    public void passRate_withLinkedIds_usesLinkedScopeAsDenominator() {
        TestRun r = run();
        r.setLinkedTestCaseIds(Arrays.asList("A", "B", "C", "D"));
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.FAILED));
        // result for an unlinked case must not count
        r.addResult(result("X", TestResultStatus.PASSED));
        assertThat(r.getPassRate()).isEqualTo(25.0);
        assertThat(r.getPassRateLabel()).isEqualTo("25.0");
    }

    @Test
    public void pendingLinkedCount_countsMissingAndPendingResults() {
        TestRun r = run();
        assertThat(r.getPendingLinkedCount()).isZero();
        r.setLinkedTestCaseIds(Arrays.asList("A", "B", "C"));
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.PENDING));
        assertThat(r.getPendingLinkedCount()).isEqualTo(2);
    }

    @Test
    public void statusCounters() {
        TestRun r = run();
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.PASSED));
        r.addResult(result("C", TestResultStatus.FAILED));
        r.addResult(result("D", TestResultStatus.BLOCKED));
        r.addResult(result("E", TestResultStatus.SKIPPED));
        r.addResult(result("F", TestResultStatus.FALSE_POSITIVE));
        r.addResult(result("G", TestResultStatus.PENDING));
        assertThat(r.getPassedCount()).isEqualTo(2);
        assertThat(r.getFailedCount()).isEqualTo(1);
        assertThat(r.getBlockedCount()).isEqualTo(1);
        assertThat(r.getSkippedCount()).isEqualTo(1);
        assertThat(r.getFalsePositiveCount()).isEqualTo(1);
        assertThat(r.getTotalCount()).isEqualTo(7);
    }

    @Test
    public void addResult_replacesExistingResultForSameCase() {
        TestRun r = run();
        r.addResult(result("A", TestResultStatus.FAILED));
        r.addResult(result("A", TestResultStatus.PASSED));
        assertThat(r.getResults()).hasSize(1);
        assertThat(r.getResultFor("A")).get()
            .extracting(TestCaseResult::getStatus).isEqualTo(TestResultStatus.PASSED);
        assertThat(r.getResultFor("missing")).isEmpty();
    }

    @Test
    public void resultWithoutTestCaseId_doesNotBreakLookupOrUpsert() {
        TestRun r = run();
        TestCaseResult withoutId = result("tmp", TestResultStatus.FAILED);
        withoutId.setTestCaseId(null);
        r.addResult(withoutId);

        assertThat(r.getResultFor("A")).isEmpty();
        assertThat(r.getResultFor(null)).isEmpty();

        r.addResult(result("A", TestResultStatus.FAILED));
        r.addResult(result("A", TestResultStatus.PASSED));
        assertThat(r.getResults()).hasSize(2).contains(withoutId);
        assertThat(r.getResultFor("A")).get()
            .extracting(TestCaseResult::getStatus).isEqualTo(TestResultStatus.PASSED);
    }

    @Test
    public void results_areUnmodifiableAndSetterCopies() {
        TestRun r = run();
        List<TestCaseResult> src = new java.util.ArrayList<>();
        src.add(result("A", TestResultStatus.PASSED));
        r.setResults(src);
        src.add(result("B", TestResultStatus.PASSED));
        assertThat(r.getResults()).hasSize(1);
        assertThatThrownBy(() -> r.getResults().add(result("C", TestResultStatus.PASSED)))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    public void setResults_rejectsNullListAndNullEntries() {
        TestRun r = run();
        assertThatThrownBy(() -> r.setResults(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> r.setResults(Arrays.asList(result("A", TestResultStatus.PASSED), null)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(r.getResults()).isEmpty();
    }

    @Test
    public void linkedIds_deduplicateTrimAndIgnoreBlank() {
        TestRun r = run();
        r.setLinkedTestCaseIds(Arrays.asList("A", "B", "A"));
        assertThat(r.getLinkedTestCaseIds()).containsExactly("A", "B");

        r.addLinkedTestCaseId("  C  ");
        r.addLinkedTestCaseId("B");
        r.addLinkedTestCaseId(" ");
        r.addLinkedTestCaseId(null);
        assertThat(r.getLinkedTestCaseIds()).containsExactly("A", "B", "C");
        assertThat(r.getLinkedTestCaseCount()).isEqualTo(3);

        r.setLinkedTestCaseIds(null);
        assertThat(r.getLinkedTestCaseIds()).isEmpty();
    }

    @Test
    public void removeLinkedTestCaseId_dropsIdAndResult() {
        TestRun r = run();
        r.setLinkedTestCaseIds(Arrays.asList("A", "B"));
        r.addResult(result("A", TestResultStatus.PASSED));
        r.addResult(result("B", TestResultStatus.FAILED));

        r.removeLinkedTestCaseId(" A ");
        r.removeLinkedTestCaseId(null);
        r.removeLinkedTestCaseId("");

        assertThat(r.getLinkedTestCaseIds()).containsExactly("B");
        assertThat(r.getResultFor("A")).isEmpty();
        assertThat(r.getResultFor("B")).isPresent();
    }

    @Test
    public void projectScope_isTrimmedAndNullSafe() {
        TestRun r = run();
        r.setProjectScope("  Demo ");
        assertThat(r.getProjectScope()).isEqualTo("Demo");
        r.setProjectScope(null);
        assertThat(r.getProjectScope()).isEmpty();
    }

    @Test
    public void duration_usesStartAndFinish() {
        TestRun r = run();
        Instant start = Instant.parse("2026-01-01T10:00:00Z");
        r.setStartedAt(start);

        r.setFinishedAt(start.plusMillis(250));
        assertThat(r.getDurationMs()).isEqualTo(250);
        assertThat(r.getDurationFormatted()).isEqualTo("250ms");

        r.setFinishedAt(start.plusMillis(1500));
        assertThat(r.getDurationFormatted()).matches("1[.,]5s");

        r.setFinishedAt(start.plusSeconds(125));
        assertThat(r.getDurationFormatted()).isEqualTo("2m 5s");
    }

    @Test
    public void duration_withoutStart_isZero() {
        TestRun r = run();
        r.setStartedAt(null);
        assertThat(r.getDurationMs()).isZero();
        assertThat(r.getStartedAtDisplay()).isEqualTo("—");
    }

    @Test
    public void startedAtDisplay_isFormattedWhenSet() {
        TestRun r = run();
        r.setStartedAt(Instant.parse("2026-01-01T10:00:00Z"));
        assertThat(r.getStartedAtDisplay()).isNotBlank().isNotEqualTo("—");
    }
}
