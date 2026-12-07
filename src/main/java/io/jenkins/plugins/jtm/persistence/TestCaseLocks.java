package io.jenkins.plugins.jtm.persistence;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One monitor per test case id so all read-modify-write mutations of the same
 * {@link io.jenkins.plugins.jtm.core.domain.TestCase} (UI edits, pipeline status updates, API)
 * serialize and cannot overwrite each other with stale snapshots.
 */
public final class TestCaseLocks {

    private static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    private TestCaseLocks() {}

    public static Object lockFor(String testCaseId) {
        return LOCKS.computeIfAbsent(Objects.requireNonNull(testCaseId), k -> new Object());
    }
}
