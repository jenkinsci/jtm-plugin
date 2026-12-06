package io.jenkins.plugins.jtm.export;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class FlatExportRowTest {

    @Test
    public void exposesAllFieldsAndJobBuildLabel() {
        FlatExportRow row = new FlatExportRow(
            "RUN-1", "Nightly", "my-job", 42, "Demo",
            "TC-1", "Login", "PASSED", "alice", "1. Open");

        assertThat(row.getRunId()).isEqualTo("RUN-1");
        assertThat(row.getRunName()).isEqualTo("Nightly");
        assertThat(row.getJobName()).isEqualTo("my-job");
        assertThat(row.getBuildNumber()).isEqualTo(42);
        assertThat(row.getProjectScope()).isEqualTo("Demo");
        assertThat(row.getTestCaseId()).isEqualTo("TC-1");
        assertThat(row.getTitle()).isEqualTo("Login");
        assertThat(row.getStatus()).isEqualTo("PASSED");
        assertThat(row.getAssignee()).isEqualTo("alice");
        assertThat(row.getStepsSummary()).isEqualTo("1. Open");
        assertThat(row.getJobBuildLabel()).isEqualTo("my-job #42");
    }
}
