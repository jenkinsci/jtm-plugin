package io.jenkins.plugins.jtm.core.domain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestCaseResultTest {

    @Test
    public void constructor_requiresIdAndStatus() {
        assertThatThrownBy(() -> new TestCaseResult(null, TestCaseResult.TestResultStatus.PASSED, 0))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new TestCaseResult("TC-1", null, 0))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    public void constructor_setsTimestampAndEmptyStepLists() {
        TestCaseResult r = new TestCaseResult("TC-1", TestCaseResult.TestResultStatus.FAILED, 5);
        assertThat(r.getTestCaseId()).isEqualTo("TC-1");
        assertThat(r.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);
        assertThat(r.getDurationMs()).isEqualTo(5);
        assertThat(r.getTimestamp()).isNotNull();
        assertThat(r.getStepStatuses()).isEmpty();
        assertThat(r.getStepComments()).isEmpty();
    }

    @Test
    public void statusLabel_isReadable() {
        assertThat(TestCaseResult.TestResultStatus.PASSED.getLabel()).isEqualTo("Passed");
        assertThat(TestCaseResult.TestResultStatus.FAILED.getLabel()).isEqualTo("Failed");
        assertThat(TestCaseResult.TestResultStatus.BLOCKED.getLabel()).isEqualTo("Blocked");
        assertThat(TestCaseResult.TestResultStatus.SKIPPED.getLabel()).isEqualTo("Skipped");
        assertThat(TestCaseResult.TestResultStatus.PENDING.getLabel()).isEqualTo("Pending");
        assertThat(TestCaseResult.TestResultStatus.FALSE_POSITIVE.getLabel()).isEqualTo("False positive");
    }

    @Test
    public void durationFormatted_coversAllRanges() {
        TestCaseResult r = new TestCaseResult("TC-1", TestCaseResult.TestResultStatus.PASSED, 999);
        assertThat(r.getDurationFormatted()).isEqualTo("999ms");
        r.setDurationMs(1500);
        assertThat(r.getDurationFormatted()).isEqualTo("1.50s");
        r.setDurationMs(61_500);
        assertThat(r.getDurationFormatted()).isEqualTo("1m 1.5s");
    }

    @Test
    public void durationFormatted_ignoresDefaultLocale() {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            TestCaseResult r = new TestCaseResult("TC-1", TestCaseResult.TestResultStatus.PASSED, 1500);
            assertThat(r.getDurationFormatted()).isEqualTo("1.50s");
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    public void stepLists_areCopiedUnmodifiableAndNullSafe() {
        TestCaseResult r = new TestCaseResult();
        List<TestStep.StepStatus> statuses = new ArrayList<>(List.of(TestStep.StepStatus.PASSED));
        List<String> comments = new ArrayList<>(List.of("ok"));
        r.setStepStatuses(statuses);
        r.setStepComments(comments);
        statuses.add(TestStep.StepStatus.FAILED);
        comments.add("late");

        assertThat(r.getStepStatuses()).containsExactly(TestStep.StepStatus.PASSED);
        assertThat(r.getStepComments()).containsExactly("ok");
        assertThatThrownBy(() -> r.getStepStatuses().add(TestStep.StepStatus.BLOCKED))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> r.getStepComments().add("x"))
            .isInstanceOf(UnsupportedOperationException.class);

        r.setStepStatuses(null);
        r.setStepComments(null);
        assertThat(r.getStepStatuses()).isEmpty();
        assertThat(r.getStepComments()).isEmpty();
    }
}
