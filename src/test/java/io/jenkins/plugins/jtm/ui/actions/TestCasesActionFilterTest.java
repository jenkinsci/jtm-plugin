package io.jenkins.plugins.jtm.ui.actions;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class TestCasesActionFilterTest {

    private static TestCase tc(String id, TestCase.TestCaseType type, TestCase.TestCaseStatus status) {
        return TestCase.builder().id(id).title("Case " + id).type(type).lastStatus(status).build();
    }

    private static final List<TestCase> CASES = List.of(
        tc("TC-1", TestCase.TestCaseType.MANUAL, TestCase.TestCaseStatus.PASSED),
        tc("TC-2", TestCase.TestCaseType.MANUAL, TestCase.TestCaseStatus.FAILED),
        tc("TC-3", TestCase.TestCaseType.AUTOMATED, TestCase.TestCaseStatus.BLOCKED),
        tc("TC-4", TestCase.TestCaseType.AUTOMATED, TestCase.TestCaseStatus.FAILED));

    private static List<String> ids(List<TestCase> cases) {
        return cases.stream().map(TestCase::getId).toList();
    }

    @Test
    public void statusFailed_returnsOnlyFailedCases() {
        assertThat(ids(TestCasesAction.filter(CASES, null, null, "FAILED")))
            .containsExactly("TC-2", "TC-4");
    }

    @Test
    public void statusBlocked_isCaseInsensitive() {
        assertThat(ids(TestCasesAction.filter(CASES, null, null, " blocked ")))
            .containsExactly("TC-3");
    }

    @Test
    public void statusCombinesWithTypeAndQuery() {
        assertThat(ids(TestCasesAction.filter(CASES, null, "AUTOMATED", "FAILED")))
            .containsExactly("TC-4");
        assertThat(ids(TestCasesAction.filter(CASES, "tc-2", null, "FAILED")))
            .containsExactly("TC-2");
    }

    @Test
    public void blankFilters_returnAllCases() {
        assertThat(TestCasesAction.filter(CASES, "", " ", null)).hasSize(4);
    }
}
