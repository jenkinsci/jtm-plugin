package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Parallel pipelines and UI edits must not lose test case updates (status, version, flaky score).
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmTestCaseConcurrentUpdateTest {

    private static final int THREADS = 8;
    private static final int UPDATES_PER_THREAD = 50;

    @Test
    public void concurrentStatusUpdates_doNotLoseVersions(JenkinsRule j) throws Exception {
        TestCaseService svc = TestCaseService.get();
        String id = "TC-CONC-STATUS";
        svc.createTestCaseWithFixedId(id, "Concurrent status", TestCase.TestCaseType.AUTOMATED,
            TestCase.Priority.MEDIUM, "tester");
        int startVersion = svc.getByIdOrThrow(id).getVersion();

        runConcurrently(t -> () -> {
            for (int i = 0; i < UPDATES_PER_THREAD; i++) {
                svc.updateStatus(id, TestCase.TestCaseStatus.PASSED, "pipeline-" + t, i, 0);
            }
            return null;
        });

        TestCase result = svc.getByIdOrThrow(id);
        assertThat(result.getVersion()).isEqualTo(startVersion + THREADS * UPDATES_PER_THREAD);
    }

    @Test
    public void concurrentContentEditAndStatusUpdate_keepBothChanges(JenkinsRule j) throws Exception {
        TestCaseService svc = TestCaseService.get();
        String id = "TC-CONC-MIXED";
        svc.createTestCaseWithFixedId(id, "Mixed", TestCase.TestCaseType.AUTOMATED,
            TestCase.Priority.MEDIUM, "tester");
        int startVersion = svc.getByIdOrThrow(id).getVersion();
        AtomicInteger edits = new AtomicInteger();

        runConcurrently(t -> () -> {
            for (int i = 0; i < UPDATES_PER_THREAD; i++) {
                if (t % 2 == 0) {
                    svc.updateStatus(id, TestCase.TestCaseStatus.FAILED, "pipeline-" + t, i, 0);
                } else {
                    svc.updateTestCaseContent(id, "Mixed " + t + "-" + i, "", "", "",
                        Collections.emptyList(), null, null, null, null, null, null, null, "", "ui");
                    edits.incrementAndGet();
                }
            }
            return null;
        });

        TestCase result = svc.getByIdOrThrow(id);
        assertThat(result.getVersion()).isEqualTo(startVersion + THREADS * UPDATES_PER_THREAD);
        assertThat(result.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.FAILED);
        assertThat(edits.get()).isEqualTo(THREADS / 2 * UPDATES_PER_THREAD);
    }

    @Test
    public void concurrentCreateWithSameFixedId_onlyOneSucceeds(JenkinsRule j) throws Exception {
        TestCaseService svc = TestCaseService.get();
        String id = "TC-CONC-CREATE";
        AtomicInteger created = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        runConcurrently(t -> () -> {
            try {
                svc.createTestCaseWithFixedId(id, "Created by " + t, TestCase.TestCaseType.AUTOMATED,
                    TestCase.Priority.MEDIUM, "pipeline-" + t);
                created.incrementAndGet();
            } catch (IllegalArgumentException e) {
                rejected.incrementAndGet();
            }
            return null;
        });

        assertThat(created.get()).isEqualTo(1);
        assertThat(rejected.get()).isEqualTo(THREADS - 1);
    }

    @Test
    public void concurrentAutoCreateOfMissingCase_keepsEveryStatusUpdate(JenkinsRule j) throws Exception {
        TestCaseService svc = TestCaseService.get();
        String id = "TC-CONC-AUTOCREATE";
        // Version of a freshly created fixed-id case, used as the baseline.
        int createdVersion = svc.createTestCaseWithFixedId("TC-CONC-AUTOCREATE-REF", "Ref",
            TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "tester").getVersion();
        AtomicInteger created = new AtomicInteger();

        // Same flow as PublishResultsStep with createMissingTestCases: create if absent, then update status.
        runConcurrently(t -> () -> {
            if (svc.createTestCaseWithFixedIdIfAbsent(id, "Auto: " + id, TestCase.TestCaseType.AUTOMATED,
                    TestCase.Priority.MEDIUM, "pipeline", "")) {
                created.incrementAndGet();
            }
            svc.updateStatus(id, TestCase.TestCaseStatus.PASSED, "pipeline-" + t, t, 0);
            return null;
        });

        assertThat(created.get()).isEqualTo(1);
        TestCase result = svc.getByIdOrThrow(id);
        assertThat(result.getVersion()).isEqualTo(createdVersion + THREADS);
        assertThat(result.getLastStatus()).isEqualTo(TestCase.TestCaseStatus.PASSED);
    }

    private interface TaskFactory {
        Callable<Void> create(int threadIndex);
    }

    private static void runConcurrently(TaskFactory factory) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Void>> futures = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                Callable<Void> task = factory.create(t);
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            for (Future<Void> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
