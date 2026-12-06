package io.jenkins.plugins.jtm.core.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestCaseTest {

    private static TestCase.Builder minimal() {
        return TestCase.builder().id("TC-1").title("Login");
    }

    @Test
    public void builder_appliesDefaults() {
        TestCase tc = minimal().build();
        assertThat(tc.getVersion()).isEqualTo(1);
        assertThat(tc.getDescription()).isEmpty();
        assertThat(tc.getPreconditions()).isEmpty();
        assertThat(tc.getExpectedResult()).isEmpty();
        assertThat(tc.getSteps()).isEmpty();
        assertThat(tc.getTags()).isEmpty();
        assertThat(tc.getType()).isEqualTo(TestCase.TestCaseType.MANUAL);
        assertThat(tc.getPriority()).isEqualTo(TestCase.Priority.MEDIUM);
        assertThat(tc.getRisk()).isEqualTo(TestCase.Risk.MEDIUM);
        assertThat(tc.getLifecycleStatus()).isEqualTo(TestCase.LifecycleStatus.DRAFT);
        assertThat(tc.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PENDING);
        assertThat(tc.getProjectScope()).isEmpty();
        assertThat(tc.getCreatedAt()).isNotNull();
        assertThat(tc.getUpdatedAt()).isNotNull();
        assertThat(tc.getLastBuildNumber()).isNull();
        assertThat(tc.getFlakyScore()).isZero();
    }

    @Test
    public void builder_nullEnumsFallBackToDefaults() {
        TestCase tc = minimal()
            .type(null).priority(null).risk(null).lifecycleStatus(null).lastStatus(null)
            .projectScope(null)
            .build();
        assertThat(tc.getType()).isEqualTo(TestCase.TestCaseType.MANUAL);
        assertThat(tc.getPriority()).isEqualTo(TestCase.Priority.MEDIUM);
        assertThat(tc.getRisk()).isEqualTo(TestCase.Risk.MEDIUM);
        assertThat(tc.getLifecycleStatus()).isEqualTo(TestCase.LifecycleStatus.DRAFT);
        assertThat(tc.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PENDING);
        assertThat(tc.getProjectScope()).isEmpty();
    }

    @Test
    public void builder_requiresIdAndTitle() {
        assertThatThrownBy(() -> TestCase.builder().title("t").build())
            .isInstanceOf(NullPointerException.class).hasMessageContaining("id");
        assertThatThrownBy(() -> TestCase.builder().id("x").build())
            .isInstanceOf(NullPointerException.class).hasMessageContaining("title");
    }

    @Test
    public void builder_clampsFlakyScore() {
        assertThat(minimal().flakyScore(-5).build().getFlakyScore()).isZero();
        assertThat(minimal().flakyScore(250).build().getFlakyScore()).isEqualTo(100);
        assertThat(minimal().flakyScore(42).build().getFlakyScore()).isEqualTo(42);
    }

    @Test
    public void lists_areDefensivelyCopiedAndUnmodifiable() {
        List<String> tags = new ArrayList<>(List.of("smoke"));
        List<TestStep> steps = new ArrayList<>(List.of(new TestStep(1, "Open", "Visible")));
        TestCase tc = minimal().tags(tags).steps(steps).build();
        tags.add("late");
        steps.clear();
        assertThat(tc.getTags()).containsExactly("smoke");
        assertThat(tc.getSteps()).hasSize(1);
        assertThatThrownBy(() -> tc.getTags().add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> tc.getSteps().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    public void isFlaky_thresholdIs40() {
        assertThat(minimal().flakyScore(39).build().isFlaky()).isFalse();
        assertThat(minimal().flakyScore(40).build().isFlaky()).isTrue();
    }

    @Test
    public void isExecutable_onlyWhenReady() {
        for (TestCase.LifecycleStatus s : TestCase.LifecycleStatus.values()) {
            assertThat(minimal().lifecycleStatus(s).build().isExecutable())
                .as(s.name())
                .isEqualTo(s == TestCase.LifecycleStatus.READY);
        }
    }

    @Test
    public void toBuilder_roundTripsAllFields() {
        Instant created = Instant.parse("2026-01-01T00:00:00Z");
        TestCase original = minimal()
            .version(3).parentSuiteId("S-1").description("d").preconditions("p")
            .expectedResult("e").steps(List.of(new TestStep(1, "a", "b")))
            .type(TestCase.TestCaseType.AUTOMATED).priority(TestCase.Priority.CRITICAL)
            .risk(TestCase.Risk.HIGH).tags(List.of("t1"))
            .lifecycleStatus(TestCase.LifecycleStatus.READY).linkedJob("job")
            .requirementId("REQ-1").jiraTicket("JIRA-1").projectScope("Demo")
            .createdAt(created).updatedAt(created).createdBy("alice").updatedBy("bob")
            .lastStatus(TestCase.TestCaseStatus.FAILED).lastRunAt(created).lastRunBy("carol")
            .lastBuildNumber(12).flakyScore(50)
            .build();

        TestCase copy = original.toBuilder().build();

        assertThat(copy).usingRecursiveComparison().isEqualTo(original);
    }

    @Test
    public void withStatus_returnsNewVersionAndKeepsOriginal() {
        TestCase original = minimal().version(2).build();
        TestCase updated = original.withStatus(TestCase.TestCaseStatus.PASSED, "jenkins", 42, 15);

        assertThat(updated).isNotSameAs(original);
        assertThat(updated.getVersion()).isEqualTo(3);
        assertThat(updated.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PASSED);
        assertThat(updated.getLastRunBy()).isEqualTo("jenkins");
        assertThat(updated.getUpdatedBy()).isEqualTo("jenkins");
        assertThat(updated.getLastBuildNumber()).isEqualTo(42);
        assertThat(updated.getLastRunAt()).isNotNull();
        assertThat(updated.getFlakyScore()).isEqualTo(15);
        assertThat(updated.getTitle()).isEqualTo("Login");

        assertThat(original.getVersion()).isEqualTo(2);
        assertThat(original.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PENDING);
        assertThat(original.getLastRunAt()).isNull();
    }

    @Test
    public void equalsAndHashCode_useIdOnly() {
        TestCase a = minimal().title("A").build();
        TestCase b = minimal().title("B").build();
        TestCase c = TestCase.builder().id("TC-2").title("A").build();
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(c);
        assertThat(a).isNotEqualTo("TC-1");
    }

    @Test
    public void toString_containsIdAndTitle() {
        assertThat(minimal().build().toString()).contains("TC-1").contains("Login").contains("PENDING");
    }
}
