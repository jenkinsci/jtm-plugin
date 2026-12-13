package io.jenkins.plugins.jtm.persistence;

import io.jenkins.plugins.jtm.JtmJenkinsExtension;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs are listed newest first; runs without a start time come last. */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmStoreRunOrderTest {

    private static TestRun saveRun(JtmStore store, String job, int build, Instant startedAt) {
        TestRun run = new TestRun(store.generateRunId(), job, build);
        run.setStartedAt(startedAt);
        store.saveRun(run);
        return run;
    }

    @Test
    public void findRecentRuns_newestFirstAndUnstartedLast(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        TestRun noStart = saveRun(store, "order-job", 1, null);
        TestRun older = saveRun(store, "order-job", 2, Instant.parse("2026-01-01T10:00:00Z"));
        TestRun newer = saveRun(store, "order-job", 3, Instant.parse("2026-01-02T10:00:00Z"));

        assertThat(store.findRecentRuns(100))
            .filteredOn(r -> "order-job".equals(r.getJobName()))
            .extracting(TestRun::getId)
            .containsExactly(newer.getId(), older.getId(), noStart.getId());
    }

    @Test
    public void findRunsPaginated_newestFirstAndUnstartedLast(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        TestRun noStart = saveRun(store, "paged-job", 1, null);
        TestRun older = saveRun(store, "paged-job", 2, Instant.parse("2026-01-01T10:00:00Z"));
        TestRun newer = saveRun(store, "paged-job", 3, Instant.parse("2026-01-02T10:00:00Z"));

        assertThat(store.findRunsPaginated(0, 1, "paged-job"))
            .extracting(TestRun::getId)
            .containsExactly(newer.getId());
        assertThat(store.findRunsPaginated(0, 100, "paged-job"))
            .extracting(TestRun::getId)
            .containsExactly(newer.getId(), older.getId(), noStart.getId());
    }
}
