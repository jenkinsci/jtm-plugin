package io.jenkins.plugins.jtm.persistence;

import io.jenkins.plugins.jtm.JtmJenkinsExtension;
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
 * Concurrent registrations must leave a valid project registry file on disk that contains every
 * registered scope; unsynchronized, non-atomic writes corrupted the JSON or lost updates.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmStoreProjectRegistryTest {

    private static final int THREADS = 8;
    private static final int SCOPES_PER_THREAD = 50;

    @Test
    public void concurrentRegistrations_arePersistedCompletely(JenkinsRule j) throws Exception {
        JtmStore store = JtmStore.get();
        store.resetAllData();
        store.reloadFromDisk();

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < THREADS; t++) {
                int thread = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < SCOPES_PER_THREAD; i++) {
                        store.registerProjectScope(String.format("scope-%d-%03d", thread, i));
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

        store.reloadFromDisk();

        List<String> scopes = store.findDistinctProjectScopes();
        for (int t = 0; t < THREADS; t++) {
            for (int i = 0; i < SCOPES_PER_THREAD; i++) {
                assertThat(scopes).contains(String.format("scope-%d-%03d", t, i));
            }
        }
    }
}
