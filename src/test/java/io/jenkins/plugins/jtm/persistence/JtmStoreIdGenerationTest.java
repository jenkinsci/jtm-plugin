package io.jenkins.plugins.jtm.persistence;

import io.jenkins.plugins.jtm.JtmJenkinsExtension;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.domain.TestSuite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ids must stay unique across restarts, even when the entity holding the highest id was deleted;
 * otherwise old runs suddenly reference an unrelated new test case.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmStoreIdGenerationTest {

    @Test
    public void deletedTestCaseId_isNotReusedAfterRestart(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        store.reloadFromDisk();

        String id = store.generateTestCaseId();
        store.saveTestCase(TestCase.builder()
            .id(id)
            .title("Deleted later")
            .createdAt(Instant.now())
            .updatedAt(Instant.now())
            .build());
        assertThat(store.deleteTestCase(id)).isTrue();

        store.reloadFromDisk();

        String next = store.generateTestCaseId();
        assertThat(next).isNotEqualTo(id);
        assertThat(numberOf(next)).isGreaterThan(numberOf(id));
    }

    @Test
    public void deletedRunAndSuiteIds_areNotReusedAfterRestart(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        store.reloadFromDisk();

        String runId = store.generateRunId();
        store.saveRun(new TestRun(runId, "id-job", 1));
        assertThat(store.deleteRun(runId)).isTrue();

        String suiteId = store.generateSuiteId();
        store.saveSuite(new TestSuite(suiteId, "Deleted suite", null));
        assertThat(store.deleteSuite(suiteId)).isTrue();

        store.reloadFromDisk();

        assertThat(numberOf(store.generateRunId())).isGreaterThan(numberOf(runId));
        assertThat(numberOf(store.generateSuiteId())).isGreaterThan(numberOf(suiteId));
    }

    @Test
    public void unusedGeneratedId_isNotReusedAfterRestart(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        store.reloadFromDisk();

        String issued = store.generateTestCaseId();
        store.reloadFromDisk();

        assertThat(numberOf(store.generateTestCaseId())).isGreaterThan(numberOf(issued));
    }

    private static long numberOf(String id) {
        return Long.parseLong(id.substring(id.lastIndexOf('-') + 1));
    }
}
