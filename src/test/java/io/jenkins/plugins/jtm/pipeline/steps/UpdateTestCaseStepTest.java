package io.jenkins.plugins.jtm.pipeline.steps;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class UpdateTestCaseStepTest {

    @Test
    void status_isNormalizedCaseInsensitively() {
        assertThat(new UpdateTestCaseStep("TC-1", "passed").getStatus()).isEqualTo("PASSED");
        assertThat(new UpdateTestCaseStep("TC-1", " False_Positive ").getStatus())
            .isEqualTo("FALSE_POSITIVE");
    }

    @Test
    void status_isNormalizedIndependentOfDefaultLocale() {
        Locale previous = Locale.getDefault();
        try {
            // In the Turkish locale "i".toUpperCase() yields a dotted capital I.
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertThat(new UpdateTestCaseStep("TC-1", "failed").getStatus()).isEqualTo("FAILED");
            assertThat(new UpdateTestCaseStep("TC-1", "skipped").getStatus()).isEqualTo("SKIPPED");
            assertThat(new UpdateTestCaseStep("TC-1", "false_positive").getStatus())
                .isEqualTo("FALSE_POSITIVE");
        } finally {
            Locale.setDefault(previous);
        }
    }
}
