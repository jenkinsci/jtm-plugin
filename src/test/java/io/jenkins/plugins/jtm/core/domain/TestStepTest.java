package io.jenkins.plugins.jtm.core.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestStepTest {

    @Test
    public void defaultStatusIsNotRun() {
        assertThat(new TestStep().getStatus()).isEqualTo(TestStep.StepStatus.NOT_RUN);
        TestStep s = new TestStep(2, "Click", "Saved");
        assertThat(s.getStatus()).isEqualTo(TestStep.StepStatus.NOT_RUN);
        assertThat(s.getOrderIndex()).isEqualTo(2);
        assertThat(s.getAction()).isEqualTo("Click");
        assertThat(s.getExpectedResult()).isEqualTo("Saved");
    }

    @Test
    public void constructor_requiresAction() {
        assertThatThrownBy(() -> new TestStep(1, null, "x")).isInstanceOf(NullPointerException.class);
    }

    @Test
    public void setStatus_nullFallsBackToNotRun() {
        TestStep s = new TestStep();
        s.setStatus(TestStep.StepStatus.FAILED);
        assertThat(s.getStatus()).isEqualTo(TestStep.StepStatus.FAILED);
        s.setStatus(null);
        assertThat(s.getStatus()).isEqualTo(TestStep.StepStatus.NOT_RUN);
    }
}
