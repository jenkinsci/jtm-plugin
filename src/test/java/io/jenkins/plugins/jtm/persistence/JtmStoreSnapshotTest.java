package io.jenkins.plugins.jtm.persistence;

import io.jenkins.plugins.jtm.JtmJenkinsExtension;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.domain.TestSuite;
import io.jenkins.plugins.jtm.core.service.TestSuiteService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The store must never hand out (or keep) the instance held in its index, otherwise a reader
 * (e.g. the dashboard) can iterate a run while another thread mutates it.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmStoreSnapshotTest {

    @Test
    public void findRunById_returnsDetachedCopy(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        TestRun run = new TestRun(store.generateRunId(), "snapshot-job", 1);
        store.saveRun(run);

        TestRun first = store.findRunById(run.getId()).orElseThrow();
        TestRun second = store.findRunById(run.getId()).orElseThrow();
        assertThat(first).isNotSameAs(second);

        first.addResult(new TestCaseResult("TC-SNAP-1", TestCaseResult.TestResultStatus.PASSED, 1L));
        first.setNotes("changed");

        TestRun reloaded = store.findRunById(run.getId()).orElseThrow();
        assertThat(reloaded.getResults()).isEmpty();
        assertThat(reloaded.getNotes()).isNull();
        assertThat(second.getResults()).isEmpty();
    }

    @Test
    public void saveRun_storesSnapshotOfCallerInstance(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        TestRun run = new TestRun(store.generateRunId(), "snapshot-job", 2);
        run.addResult(new TestCaseResult("TC-SNAP-1", TestCaseResult.TestResultStatus.PASSED, 1L));
        store.saveRun(run);

        run.addResult(new TestCaseResult("TC-SNAP-2", TestCaseResult.TestResultStatus.FAILED, 1L));

        assertThat(store.findRunById(run.getId()).orElseThrow().getResults())
            .extracting(TestCaseResult::getTestCaseId)
            .containsExactly("TC-SNAP-1");
        assertThat(store.findRecentRuns(100))
            .filteredOn(r -> r.getId().equals(run.getId()))
            .singleElement()
            .satisfies(r -> assertThat(r).isNotSameAs(run))
            .satisfies(r -> assertThat(r.getResults()).hasSize(1));
    }

    @Test
    public void findSuiteById_returnsDetachedCopy(JenkinsRule j) {
        JtmStore store = JtmStore.get();
        TestSuite suite = new TestSuite(store.generateSuiteId(), "Snapshot", null);
        store.saveSuite(suite);
        suite.addTestCase("TC-AFTER-SAVE");

        TestSuite copy = store.findSuiteById(suite.getId()).orElseThrow();
        copy.addTestCase("TC-ON-COPY");

        assertThat(store.findSuiteById(suite.getId()).orElseThrow().getTestCaseIds()).isEmpty();
    }

    @Test
    public void concurrentAssignTestCase_keepsAllAssignments(JenkinsRule j) throws Exception {
        TestSuiteService svc = TestSuiteService.get();
        TestSuite suite = svc.createSuite("Concurrent", null, "qa");
        int threads = 8;
        int perThread = 25;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                int thread = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        svc.assignTestCase(suite.getId(), "TC-" + thread + "-" + i, "qa");
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(svc.findById(suite.getId()).orElseThrow().getTestCaseIds())
            .hasSize(threads * perThread);
    }
}
