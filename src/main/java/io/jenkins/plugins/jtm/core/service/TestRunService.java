package io.jenkins.plugins.jtm.core.service;

import io.jenkins.plugins.jtm.core.domain.ResultAttachment;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.persistence.JtmAttachmentStore;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import io.jenkins.plugins.jtm.persistence.RunLocks;
import io.jenkins.plugins.jtm.security.AuditEntry;
import io.jenkins.plugins.jtm.security.JtmPermissions;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;

/**
 * Service managing the lifecycle of TestRun objects.
 *
 * <p>Handles run creation, result publishing, and finalization.
 * All operations enforce appropriate permissions.
 *
 * @author JTM Development Team
 */
public final class TestRunService {

    private static final Logger LOG = Logger.getLogger(TestRunService.class.getName());
    private static final TestRunService INSTANCE = new TestRunService();

    private static Object lockForRun(String runId) {
        return RunLocks.lockFor(runId);
    }

    public static TestRunService get() { return INSTANCE; }

    private final JtmStore store;
    private final TestCaseService testCaseService;

    private TestRunService() {
        this.store = JtmStore.get();
        this.testCaseService = TestCaseService.get();
    }

    // ── Create ────────────────────────────────────────────────────────────────

    /**
     * Creates and starts a new test run.
     */
    public TestRun startRun(String jobName, int buildNumber, String branch,
                             String commitId, String release, String environment,
                             String triggeredBy) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);

        String id = store.generateRunId();
        TestRun run = new TestRun(id, jobName, buildNumber);
        run.setBranch(branch);
        run.setCommitId(commitId);
        run.setRelease(release);
        run.setEnvironment(environment);
        run.setTriggeredBy(triggeredBy);
        run.setStartedAt(Instant.now());

        synchronized (lockForRun(id)) {
            store.saveRun(run);
        }
        audit(AuditEntry.Action.TEST_RUN_STARTED, id, triggeredBy,
            "Started: " + jobName + " #" + buildNumber);

        LOG.info("[JTM] Started test run " + id + " for " + jobName + " #" + buildNumber);
        return run;
    }

    /**
     * Ad-hoc run from the UI (no pipeline). Finished immediately with {@link TestRun.RunStatus#PARTIAL}
     * until results are added; display name defaults to {@code jobName + " #" + buildNumber} when {@code displayName} is null.
     *
     * @param linkedTestCaseIds test cases in scope for this run (e.g. release); seeded as {@code PENDING} results.
     */
    public TestRun createAdHocRun(String displayName, String jobName, int buildNumber,
                                  String branch, String notes, List<String> linkedTestCaseIds, String user,
                                  String projectScope) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        String id = store.generateRunId();
        TestRun run = new TestRun(id, jobName, buildNumber);
        if (displayName != null && !displayName.isBlank()) {
            run.setName(displayName.trim());
        }
        run.setBranch(branch != null ? branch : "");
        run.setProjectScope(StringUtils.trimToEmpty(projectScope));
        run.setTriggeredBy(user);
        run.setNotes(notes);
        run.setLinkedTestCaseIds(linkedTestCaseIds != null ? linkedTestCaseIds : new ArrayList<>());
        Instant now = Instant.now();
        run.setStartedAt(now);
        run.setFinishedAt(now);
        run.setStatus(TestRun.RunStatus.PARTIAL);
        synchronized (lockForRun(id)) {
            store.saveRun(run);

            List<TestCaseResult> seeds = new ArrayList<>();
            for (String tcId : run.getLinkedTestCaseIds()) {
                TestCaseResult r = new TestCaseResult(tcId, TestCaseResult.TestResultStatus.PENDING, 0L);
                r.setExecutedBy(user);
                seeds.add(r);
            }
            if (!seeds.isEmpty()) {
                addResults(run.getId(), seeds, false, 0);
            }
        }

        audit(AuditEntry.Action.TEST_RUN_STARTED, id, user, "Ad-hoc run: " + run.getName());
        LOG.info("[JTM] Ad-hoc test run " + id + ": " + run.getName());
        return getByIdOrThrow(id);
    }

    /**
     * Adds test cases to an existing run’s scope and seeds {@code PENDING} results for new IDs.
     */
    public TestRun appendLinkedTestCases(String runId, List<String> newIds, String user) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        synchronized (lockForRun(runId)) {
            TestRun run = getByIdOrThrow(runId);
            List<TestCaseResult> seeds = new ArrayList<>();
            for (String raw : newIds) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String tcId = raw.trim();
                if (run.getLinkedTestCaseIds().contains(tcId)) {
                    continue;
                }
                run.addLinkedTestCaseId(tcId);
                TestCaseResult r = new TestCaseResult(tcId, TestCaseResult.TestResultStatus.PENDING, 0L);
                r.setExecutedBy(user);
                seeds.add(r);
            }
            recalculateRunStatus(run);
            store.saveRun(run);
            if (!seeds.isEmpty()) {
                addResults(runId, seeds, false, 0);
            }
            return getByIdOrThrow(runId);
        }
    }

    /**
     * Removes a test case from a run’s linked scope and deletes its result for this run.
     */
    public TestRun removeLinkedTestCase(String runId, String testCaseId, String user) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        synchronized (lockForRun(runId)) {
            TestRun run = getByIdOrThrow(runId);
            boolean hadFiles = run.getResultFor(StringUtils.trim(testCaseId))
                .map(r -> !r.getAttachments().isEmpty()).orElse(false);
            run.removeLinkedTestCaseId(testCaseId);
            recalculateRunStatus(run);
            store.saveRun(run);
            if (hadFiles) {
                JtmAttachmentStore.retainOnly(runId, testCaseId.trim(), List.of());
            }
        }
        audit(AuditEntry.Action.TEST_RUN_UPDATED, runId, user,
            "Unlinked test case from run: " + testCaseId);
        return getByIdOrThrow(runId);
    }

    /**
     * Permanently deletes a test run (UI or automation).
     */
    public void deleteRun(String runId, String user) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        synchronized (lockForRun(runId)) {
            if (!store.deleteRun(runId)) {
                throw new NoSuchElementException("TestRun not found: " + runId);
            }
        }
        audit(AuditEntry.Action.TEST_RUN_DELETED, runId, user, "Deleted test run " + runId);
        LOG.info("[JTM] Deleted test run " + runId);
    }

    // ── Read ──────────────────────────────────────────────────────────────────

    public Optional<TestRun> findById(String id) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        return store.findRunById(id);
    }

    public TestRun getByIdOrThrow(String id) {
        return findById(id).orElseThrow(() ->
            new NoSuchElementException("TestRun not found: " + id));
    }

    public List<TestRun> findRecent(int limit) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        return store.findRecentRuns(limit);
    }

    public List<TestRun> findPaginated(int page, int pageSize, String jobFilter) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        if (page < 0) page = 0;
        if (pageSize < 1 || pageSize > 100) pageSize = 20;
        return store.findRunsPaginated(page, pageSize, jobFilter);
    }

    // ── Add Results ───────────────────────────────────────────────────────────

    /** Flaky score added when a synced result flips the test case status. */
    static final int FLAKY_INCREASE = 8;

    /**
     * Adds a single result to an active run and optionally syncs the TestCase status.
     */
    public TestRun addResult(String runId, TestCaseResult result, boolean updateTestCase) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        synchronized (lockForRun(runId)) {
            TestRun run = getByIdOrThrow(runId);

            boolean replacesFiles = replacesAttachments(run, result);
            run.addResult(result);
            recalculateRunStatus(run);
            store.saveRun(run);
            if (replacesFiles) {
                JtmAttachmentStore.retainOnly(runId, result.getTestCaseId(), result.getAttachments());
            }

            if (updateTestCase) {
                syncTestCaseStatus(result, run.getBuildNumber(), FLAKY_INCREASE);
            }

            return run;
        }
    }

    /**
     * Read-modify-write of one result under the run lock: {@code change} gets the
     * current result of {@code testCaseId} ({@code null} if there is none) and
     * returns the result to store, or {@code null} to store nothing. Parallel
     * changes to the same result (two tabs, two testers) therefore build on each
     * other instead of overwriting each other with stale snapshots.
     *
     * @return the stored result, or {@code null} if {@code change} returned {@code null}
     */
    public TestCaseResult updateResult(String runId, String testCaseId,
                                       UnaryOperator<TestCaseResult> change, boolean updateTestCase) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        synchronized (lockForRun(runId)) {
            TestCaseResult prev = getByIdOrThrow(runId).getResultFor(testCaseId).orElse(null);
            TestCaseResult result = change.apply(prev);
            if (result == null) {
                return null;
            }
            return addResult(runId, result, updateTestCase).getResultFor(testCaseId).orElse(result);
        }
    }

    /**
     * Adds a batch of results to a run, optionally syncing test case statuses.
     */
    public TestRun addResults(String runId, List<TestCaseResult> results,
                               boolean updateTestCases, int buildNumber) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        synchronized (lockForRun(runId)) {
            TestRun run = getByIdOrThrow(runId);

            List<String> replacedWithFiles = new ArrayList<>();
            for (TestCaseResult result : results) {
                if (replacesAttachments(run, result)) {
                    replacedWithFiles.add(result.getTestCaseId());
                }
                run.addResult(result);
                if (updateTestCases) {
                    syncTestCaseStatus(result, buildNumber, FLAKY_INCREASE);
                }
            }

            recalculateRunStatus(run);
            store.saveRun(run);
            for (String testCaseId : replacedWithFiles) {
                run.getResultFor(testCaseId).ifPresent(kept ->
                    JtmAttachmentStore.retainOnly(runId, testCaseId, kept.getAttachments()));
            }
            return run;
        }
    }

    // ── Triage ────────────────────────────────────────────────────────────────

    /** Maximum stored length of a triage note (keeps run files small). */
    public static final int MAX_TRIAGE_NOTE = 4000;

    /**
     * Sets the analysis of one result: state and/or note ({@code null} = keep).
     * Never changes the result status. Returns the updated result.
     *
     * @throws NoSuchElementException if the run or the result does not exist
     */
    public TestCaseResult setTriage(String runId, String testCaseId, TestCaseResult.TriageState state,
                                    String note, String user) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        TestCaseResult result;
        synchronized (lockForRun(runId)) {
            TestRun run = getByIdOrThrow(runId);
            result = run.getResultFor(testCaseId)
                .orElseThrow(() -> new NoSuchElementException("No result for " + testCaseId + " in run " + runId));
            if (state != null) {
                result.setTriageState(state);
            }
            if (note != null) {
                String n = note.length() > MAX_TRIAGE_NOTE ? note.substring(0, MAX_TRIAGE_NOTE) : note;
                result.setTriageNote(n.isBlank() ? null : n);
                // A written cause means the failure has been looked at
                if (state == null && !n.isBlank()
                    && result.getTriageStateOrDefault() == TestCaseResult.TriageState.NOT_INVESTIGATED) {
                    result.setTriageState(TestCaseResult.TriageState.INVESTIGATED);
                }
            }
            result.setTriageBy(user);
            result.setTriageAt(Instant.now());
            store.saveRun(run);
        }
        if (state != null) {
            audit(AuditEntry.Action.TEST_RESULT_TRIAGED, runId, user, testCaseId + " → " + state);
        }
        return result;
    }

    /**
     * Stores an uploaded screenshot or log with one result of a run (REST API).
     * Only images and text logs, at most {@link JtmAttachmentStore#MAX_FILE_BYTES} per
     * file and {@link JtmAttachmentStore#MAX_FILES_PER_RESULT} per result. With
     * {@code replace} the result's earlier files are removed once the new file is accepted.
     *
     * @throws NoSuchElementException if the run or the result does not exist
     * @throws IllegalArgumentException if the file is not accepted (type, size, count)
     */
    public ResultAttachment addAttachment(String runId, String testCaseId, String fileName, InputStream in,
                                          boolean replace, String user) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        ResultAttachment.Kind kind = JtmAttachmentStore.kindOf(name);
        if (name.isEmpty() || kind == null) {
            throw new IllegalArgumentException("Only images (png, jpg, gif, webp) and text logs (txt, log) are accepted");
        }
        ResultAttachment added;
        synchronized (lockForRun(runId)) {
            TestRun run = getByIdOrThrow(runId);
            TestCaseResult result = run.getResultFor(testCaseId)
                .orElseThrow(() -> new NoSuchElementException("No result for " + testCaseId + " in run " + runId));
            if (!JtmAttachmentStore.canStore(runId, testCaseId)) {
                throw new IllegalArgumentException("Run or test case id cannot hold attachments: " + testCaseId);
            }
            List<ResultAttachment> list = new ArrayList<>(replace ? List.of() : result.getAttachments());
            if (list.size() >= JtmAttachmentStore.MAX_FILES_PER_RESULT) {
                throw new IllegalArgumentException("At most " + JtmAttachmentStore.MAX_FILES_PER_RESULT
                    + " attachments per result");
            }
            File dir = JtmAttachmentStore.resultDir(runId, testCaseId);
            // Copy and check the upload first, next to the result's folder (same file system,
            // name never served): a rejected upload must not remove the earlier files.
            File runDir = dir.getParentFile();
            Files.createDirectories(runDir.toPath());
            Path tmp = Files.createTempFile(runDir.toPath(), ".upload-", ".tmp");
            long size;
            File target;
            try {
                size = copyLimited(in, tmp.toFile());
                if (replace) {
                    JtmAttachmentStore.clearResult(runId, testCaseId);
                }
                Files.createDirectories(dir.toPath());
                int index = list.size();
                target = new File(dir, JtmAttachmentStore.storedName(index, name));
                while (target.exists()) {
                    target = new File(dir, JtmAttachmentStore.storedName(++index, name));
                }
                Files.move(tmp, target.toPath());
            } finally {
                Files.deleteIfExists(tmp);
            }
            added = new ResultAttachment(name, target.getName(), kind, size);
            list.add(added);
            result.setAttachments(list);
            store.saveRun(run);
        }
        LOG.fine(() -> "[JTM] attachment " + added.getFile() + " added to " + runId + "/" + testCaseId + " by " + user);
        return added;
    }

    /** Copies at most MAX_FILE_BYTES; a larger upload is removed and rejected. */
    private static long copyLimited(InputStream in, File target) throws IOException {
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (OutputStream out = Files.newOutputStream(target.toPath())) {
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > JtmAttachmentStore.MAX_FILE_BYTES) {
                    break;
                }
                out.write(buf, 0, n);
            }
        }
        if (total > JtmAttachmentStore.MAX_FILE_BYTES) {
            Files.deleteIfExists(target.toPath());
            throw new IllegalArgumentException("Attachment larger than "
                + JtmAttachmentStore.formatSize(JtmAttachmentStore.MAX_FILE_BYTES));
        }
        if (total == 0) {
            Files.deleteIfExists(target.toPath());
            throw new IllegalArgumentException("Empty attachment");
        }
        return total;
    }

    /**
     * Applies state and note of one failure to every failure of the run with the
     * same error ({@link SameError}). An open failure with a note counts as
     * investigated. Without a note on the source, existing notes are kept.
     * Never changes a result status. Returns the changed results
     * (including the source).
     */
    public List<TestCaseResult> setTriageSameError(String runId, String testCaseId, String user) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        List<TestCaseResult> changed = new ArrayList<>();
        TestCaseResult.TriageState state;
        synchronized (lockForRun(runId)) {
            TestRun run = getByIdOrThrow(runId);
            TestCaseResult source = run.getResultFor(testCaseId)
                .orElseThrow(() -> new NoSuchElementException("No result for " + testCaseId + " in run " + runId));
            String note = source.getTriageNote();
            state = source.getTriageStateOrDefault();
            if (state == TestCaseResult.TriageState.NOT_INVESTIGATED) {
                if (note == null || note.isBlank()) {
                    throw new IllegalStateException("Nothing to apply: set a state or a note first");
                }
                state = TestCaseResult.TriageState.INVESTIGATED;
            }
            java.util.Set<String> ids = SameError.idsLike(run.getResults(), source);
            Instant now = Instant.now();
            for (TestCaseResult r : run.getResults()) {
                if (!ids.contains(r.getTestCaseId())) {
                    continue;
                }
                r.setTriageState(state);
                if (note != null && !note.isBlank()) {
                    r.setTriageNote(note); // without a note, keep the existing ones
                }
                r.setTriageBy(user);
                r.setTriageAt(now);
                changed.add(r);
            }
            store.saveRun(run);
        }
        audit(AuditEntry.Action.TEST_RESULT_TRIAGED, runId, user,
            testCaseId + " + " + (changed.size() - 1) + " with the same error → " + state);
        return changed;
    }

    // ── Finalize ──────────────────────────────────────────────────────────────

    /**
     * Finalizes a run — sets status, records finishedAt, persists.
     */
    public TestRun finishRun(String runId, String user) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        TestRun run;
        synchronized (lockForRun(runId)) {
            run = getByIdOrThrow(runId);

            run.finish();
            store.saveRun(run);
        }

        audit(AuditEntry.Action.TEST_RUN_FINISHED, runId, user,
            String.format(Locale.ROOT, "Finished:passRate=%.1f%%, failed=%d, blocked=%d",
                run.getPassRate(), run.getFailedCount(), run.getBlockedCount()));

        LOG.info(String.format(Locale.ROOT, "[JTM] Finished run %s: passRate=%.1f%%",
            runId, run.getPassRate()));

        return run;
    }

    // ── Private Helpers ───────────────────────────────────────────────────────

    /** Whether writing {@code result} replaces another stored result of the run that has files. */
    private static boolean replacesAttachments(TestRun run, TestCaseResult result) {
        return run.getResultFor(result.getTestCaseId())
            .filter(prev -> prev != result && !prev.getAttachments().isEmpty())
            .isPresent();
    }

    private void syncTestCaseStatus(TestCaseResult result, int buildNumber, int flakyIncrease) {
        try {
            TestCase.TestCaseStatus newStatus = mapStatus(result.getStatus());
            testCaseService.updateStatus(
                result.getTestCaseId(), newStatus,
                result.getExecutedBy() != null ? result.getExecutedBy() : "pipeline",
                buildNumber, flakyIncrease
            );
        } catch (NoSuchElementException e) {
            LOG.warning("[JTM] TestCase not found during sync: " + result.getTestCaseId());
        } catch (Exception e) {
            LOG.warning("[JTM] Failed to sync TestCase " + result.getTestCaseId() + ": " + e.getMessage());
        }
    }

    private TestCase.TestCaseStatus mapStatus(TestCaseResult.TestResultStatus s) {
        switch (s) {
            case PASSED:  return TestCase.TestCaseStatus.PASSED;
            case FAILED:  return TestCase.TestCaseStatus.FAILED;
            case BLOCKED: return TestCase.TestCaseStatus.BLOCKED;
            case SKIPPED: return TestCase.TestCaseStatus.SKIPPED;
            case FALSE_POSITIVE: return TestCase.TestCaseStatus.FALSE_POSITIVE;
            case PENDING: return TestCase.TestCaseStatus.PENDING;
            default:      return TestCase.TestCaseStatus.PENDING;
        }
    }

    private void recalculateRunStatus(TestRun run) {
        long failed = run.getFailedCount();
        long blocked = run.getBlockedCount();
        long pendingLinked = run.getPendingLinkedCount();
        long total = run.getTotalCount();
        if (failed > 0 || blocked > 0) {
            run.setStatus(TestRun.RunStatus.FAILED);
            return;
        }
        if (pendingLinked > 0) {
            run.setStatus(TestRun.RunStatus.PARTIAL);
            return;
        }
        boolean hasPending = run.getResults().stream()
            .anyMatch(r -> r.getStatus() == TestCaseResult.TestResultStatus.PENDING);
        if (hasPending || total == 0) {
            run.setStatus(TestRun.RunStatus.PARTIAL);
            return;
        }
        run.setStatus(TestRun.RunStatus.PASSED);
    }

    private void audit(AuditEntry.Action action, String runId, String user, String details) {
        store.appendAuditEntry(
            AuditEntry.builder(UUID.randomUUID().toString(), action)
                .entityType("TestRun")
                .entityId(runId)
                .performedBy(user)
                .details(details)
                .build()
        );
    }
}
