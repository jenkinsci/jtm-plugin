package io.jenkins.plugins.jtm.ui.actions;

import io.jenkins.plugins.jtm.core.domain.TestStep;
import org.junit.jupiter.api.Test;
import org.kohsuke.stapler.StaplerRequest2;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class JtmStepFormParserTest {

    private static StaplerRequest2 request(String[] actions, String[] expected) {
        StaplerRequest2 req = mock(StaplerRequest2.class);
        when(req.getParameterValues("stepAction")).thenReturn(actions);
        when(req.getParameterValues("stepExpected")).thenReturn(expected);
        return req;
    }

    @Test
    public void noStepParameters_returnsEmptyList() {
        assertThat(JtmStepFormParser.parseSteps(request(null, null))).isEmpty();
        assertThat(JtmStepFormParser.parseSteps(request(new String[0], new String[0]))).isEmpty();
    }

    @Test
    public void pairsActionsWithExpectedAndTrims() {
        List<TestStep> steps = JtmStepFormParser.parseSteps(request(
            new String[]{" Open page ", "Submit"},
            new String[]{"Page visible", " Saved "}));

        assertThat(steps).hasSize(2);
        assertThat(steps.get(0).getOrderIndex()).isEqualTo(1);
        assertThat(steps.get(0).getAction()).isEqualTo("Open page");
        assertThat(steps.get(0).getExpectedResult()).isEqualTo("Page visible");
        assertThat(steps.get(1).getOrderIndex()).isEqualTo(2);
        assertThat(steps.get(1).getAction()).isEqualTo("Submit");
        assertThat(steps.get(1).getExpectedResult()).isEqualTo("Saved");
    }

    @Test
    public void shorterArrayIsPaddedWithEmptyStrings() {
        List<TestStep> steps = JtmStepFormParser.parseSteps(request(
            new String[]{"A1", "A2", "A3"},
            new String[]{"E1"}));

        assertThat(steps).extracting(TestStep::getAction).containsExactly("A1", "A2", "A3");
        assertThat(steps).extracting(TestStep::getExpectedResult).containsExactly("E1", "", "");
    }

    @Test
    public void missingActions_yieldsEmptyActions() {
        List<TestStep> steps = JtmStepFormParser.parseSteps(request(null, new String[]{"E1", "E2"}));

        assertThat(steps).extracting(TestStep::getAction).containsExactly("", "");
        assertThat(steps).extracting(TestStep::getExpectedResult).containsExactly("E1", "E2");
    }

    @Test
    public void missingExpected_yieldsEmptyExpected() {
        List<TestStep> steps = JtmStepFormParser.parseSteps(request(new String[]{"A1"}, null));

        assertThat(steps).hasSize(1);
        assertThat(steps.get(0).getAction()).isEqualTo("A1");
        assertThat(steps.get(0).getExpectedResult()).isEmpty();
    }

    @Test
    public void nullEntriesBecomeEmptyStrings() {
        List<TestStep> steps = JtmStepFormParser.parseSteps(request(
            new String[]{null, "A2"},
            new String[]{"E1", null}));

        assertThat(steps).extracting(TestStep::getAction).containsExactly("", "A2");
        assertThat(steps).extracting(TestStep::getExpectedResult).containsExactly("E1", "");
    }
}
