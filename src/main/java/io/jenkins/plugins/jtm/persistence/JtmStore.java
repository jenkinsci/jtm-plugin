package io.jenkins.plugins.jtm.persistence;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.jenkins.plugins.jtm.core.domain.*;
import io.jenkins.plugins.jtm.security.AuditEntry;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Thread-safe persistence store for JTM domain objects.
 *
 * <p>Uses Jenkins' home directory for storage, compatible with
 * Jenkins' built-in file-based persistence. Each entity type
 * is stored in its own subdirectory as individual JSON files,
 * enabling easy migration to an external database later.
 *
 * <p>Persistence layout:
 * <pre>
 *   $JENKINS_HOME/
 *     jtm/
 *       testcases/
 *         TC-001.json
 *         TC-002.json
 *       suites/
 *         SUITE-001.json
 *       runs/
 *         RUN-001.json
 *       project-registry.json
 *       audit/
 *         2024-01/
 *           audit-2024-01-15.jsonl
 * </pre>
 *
 * <p>Designed for scalability up to 10,000+ test cases via:
 * <ul>
 *   <li>ReadWriteLock for concurrent read access</li>
 *   <li>In-memory index (ConcurrentHashMap)</li>
 *   <li>Lazy loading on startup</li>
 *   <li>Async writes via ExecutorService</li>
 * </ul>
 *
 * @author JTM Development Team
 */
public final class JtmStore {

    private static final Logger LOG = Logger.getLogger(JtmStore.class.getName());

    // ── Singleton ─────────────────────────────────────────────────────────────
    private static volatile JtmStore instance;

    public static JtmStore get() {
        if (instance == null) {
            synchronized (JtmStore.class) {
                if (instance == null) {
                    instance = new JtmStore();
                }
            }
        }
        return instance;
    }

    // ── Storage ───────────────────────────────────────────────────────────────
    private final Map<String, TestCase> testCaseIndex = new ConcurrentHashMap<>();
    private final Map<String, TestSuite> suiteIndex = new ConcurrentHashMap<>();
    private final Map<String, TestRun> runIndex = new ConcurrentHashMap<>();

    private final ReadWriteLock testCaseLock = new ReentrantReadWriteLock();
    private final ReadWriteLock suiteLock = new ReentrantReadWriteLock();
    private final ReadWriteLock runLock = new ReentrantReadWriteLock();

    /** User-registered project scopes (also merged into {@link #findDistinctProjectScopes()}). */
    private final NavigableSet<String> registeredProjectScopes = new ConcurrentSkipListSet<>();
    /** Guards modifications of {@link #registeredProjectScopes} together with writing its file. */
    private final Object registryLock = new Object();

    private static final int MAX_PROJECT_SCOPE_LEN = 120;

    private final ObjectMapper objectMapper;
    private volatile ExecutorService writeExecutor;

    // ── ID Counters ───────────────────────────────────────────────────────────
    private static final String ID_COUNTERS_FILE = "id-counters.json";
    private final ConcurrentMap<String, Long> counters = new ConcurrentHashMap<>();

    private JtmStore() {
        this.objectMapper = buildObjectMapper();
        this.writeExecutor = newWriteExecutor();
        loadAll();
    }

    private static ExecutorService newWriteExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "jtm-store-writer");
            t.setDaemon(true);
            return t;
        });
    }

    private ExecutorService ensureWriteExecutor() {
        ExecutorService exec = writeExecutor;
        if (exec != null && !exec.isShutdown() && !exec.isTerminated()) {
            return exec;
        }
        synchronized (this) {
            exec = writeExecutor;
            if (exec == null || exec.isShutdown() || exec.isTerminated()) {
                writeExecutor = newWriteExecutor();
            }
            return writeExecutor;
        }
    }

    private ObjectMapper buildObjectMapper() {
        return new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.INDENT_OUTPUT);
    }

    // ── Directory Layout ──────────────────────────────────────────────────────

    private File getJtmDir() {
        return new File(Jenkins.get().getRootDir(), "jtm");
    }

    private File getTestCasesDir() { return new File(getJtmDir(), "testcases"); }
    private File getSuitesDir() { return new File(getJtmDir(), "suites"); }
    private File getRunsDir() { return new File(getJtmDir(), "runs"); }
    private File getAuditDir() { return new File(getJtmDir(), "audit"); }

    // ── Initialization ────────────────────────────────────────────────────────

    private void loadAll() {
        loadRegisteredProjectScopes();
        loadCounters();
        loadDirectory(getTestCasesDir(), TestCase.class, testCaseIndex);
        loadDirectory(getSuitesDir(), TestSuite.class, suiteIndex);
        loadDirectory(getRunsDir(), TestRun.class, runIndex);
        LOG.info(String.format("[JTM] Loaded %d test cases, %d suites, %d runs",
            testCaseIndex.size(), suiteIndex.size(), runIndex.size()));
    }

    private File getProjectRegistryFile() {
        return new File(getJtmDir(), "project-registry.json");
    }

    private void loadRegisteredProjectScopes() {
        File f = getProjectRegistryFile();
        if (!f.exists()) {
            return;
        }
        try {
            List<String> list = objectMapper.readValue(f, new TypeReference<List<String>>() {});
            if (list == null) {
                return;
            }
            registeredProjectScopes.clear();
            for (String s : list) {
                if (s == null) {
                    continue;
                }
                String t = StringUtils.trimToEmpty(s);
                if (t.isEmpty() || t.length() > MAX_PROJECT_SCOPE_LEN) {
                    continue;
                }
                registeredProjectScopes.add(t);
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "[JTM] Failed to load project registry", e);
        }
    }

    /**
     * Must be called while holding {@link #registryLock}, so that concurrent updates neither
     * interleave on the file nor overwrite a newer snapshot with an older one. The file is
     * replaced atomically via a temporary file, so readers never see partially written JSON.
     */
    private void saveRegisteredProjectScopes() {
        File f = getProjectRegistryFile();
        writeSync(f.getParentFile(), f.getName(), new ArrayList<>(registeredProjectScopes));
    }

    /**
     * Registers a project scope for use in dropdowns before any case/run uses it.
     * Idempotent; trims and enforces a max length.
     */
    public void registerProjectScope(String raw) {
        if (raw == null) {
            return;
        }
        String key = StringUtils.trimToEmpty(raw);
        if (key.isEmpty()) {
            return;
        }
        if (key.length() > MAX_PROJECT_SCOPE_LEN) {
            key = key.substring(0, MAX_PROJECT_SCOPE_LEN).trim();
            if (key.isEmpty()) {
                return;
            }
        }
        if (key.indexOf('\n') >= 0 || key.indexOf('\r') >= 0) {
            return;
        }
        synchronized (registryLock) {
            if (registeredProjectScopes.add(key)) {
                saveRegisteredProjectScopes();
            }
        }
    }

    /** Removes a project scope from registry (does not mutate existing test cases/runs). */
    public boolean unregisterProjectScope(String raw) {
        String key = StringUtils.trimToNull(raw);
        if (key == null) {
            return false;
        }
        synchronized (registryLock) {
            boolean removed = registeredProjectScopes.remove(key);
            if (removed) {
                saveRegisteredProjectScopes();
            }
            return removed;
        }
    }

    /** Number of test cases currently assigned to this project scope. */
    public long countTestCasesForProject(String projectScope) {
        String key = StringUtils.trimToNull(projectScope);
        if (key == null) {
            return 0L;
        }
        testCaseLock.readLock().lock();
        try {
            return testCaseIndex.values().stream()
                .filter(tc -> key.equals(StringUtils.trimToEmpty(tc.getProjectScope())))
                .count();
        } finally {
            testCaseLock.readLock().unlock();
        }
    }

    /** Number of test runs currently assigned to this project key. */
    public long countRunsForProject(String projectScope) {
        String key = StringUtils.trimToNull(projectScope);
        if (key == null) {
            return 0L;
        }
        runLock.readLock().lock();
        try {
            return runIndex.values().stream()
                .filter(r -> key.equals(StringUtils.trimToEmpty(r.getProjectScope())))
                .count();
        } finally {
            runLock.readLock().unlock();
        }
    }

    private <T> void loadDirectory(File dir, Class<T> type, Map<String, T> index) {
        if (!dir.exists()) return;
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files == null) return;

        for (File file : files) {
            try {
                T entity = objectMapper.readValue(file, type);
                String id = getIdFromEntity(entity);
                if (id != null) {
                    index.put(id, entity);
                }
            } catch (IOException e) {
                LOG.log(Level.WARNING, "[JTM] Failed to load " + file.getName(), e);
            }
        }
    }

    private String getIdFromEntity(Object entity) {
        if (entity instanceof TestCase) return ((TestCase) entity).getId();
        if (entity instanceof TestSuite) return ((TestSuite) entity).getId();
        if (entity instanceof TestRun) return ((TestRun) entity).getId();
        return null;
    }

    // ── ID Generation ──────────────────────────────────────────────────────────

    /*
     * Ids are never handed out twice: the last issued number per prefix is persisted
     * (id-counters.json) before the id is returned, so deleting the newest entity and
     * restarting Jenkins does not recycle its id for an unrelated new entity.
     */

    public String generateTestCaseId() {
        return nextId("TC", testCaseIndex);
    }

    public String generateSuiteId() {
        return nextId("SUITE", suiteIndex);
    }

    public String generateRunId() {
        return nextId("RUN", runIndex);
    }

    private synchronized String nextId(String prefix, Map<String, ?> index) {
        String idPrefix = prefix + "-";
        // Existing ids still count, e.g. for data written before counters were persisted.
        long max = index.keySet().stream()
            .filter(k -> k.startsWith(idPrefix))
            .mapToLong(k -> {
                try {
                    return Long.parseLong(k.substring(idPrefix.length()));
                } catch (NumberFormatException e) {
                    return 0L;
                }
            })
            .max().orElse(0L);
        long next = Math.max(counters.getOrDefault(prefix, 0L), max) + 1;
        counters.put(prefix, next);
        writeSync(getJtmDir(), ID_COUNTERS_FILE, new TreeMap<>(counters));
        return String.format("%s%04d", idPrefix, next);
    }

    private void loadCounters() {
        File f = new File(getJtmDir(), ID_COUNTERS_FILE);
        if (!f.exists()) {
            return;
        }
        try {
            Map<String, Long> stored = objectMapper.readValue(f, new TypeReference<Map<String, Long>>() {});
            if (stored != null) {
                stored.forEach((k, v) -> {
                    if (k != null && v != null) {
                        counters.put(k, v);
                    }
                });
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "[JTM] Failed to load id counters", e);
        }
    }

    // ── TestCase CRUD ─────────────────────────────────────────────────────────

    public Optional<TestCase> findTestCaseById(String id) {
        testCaseLock.readLock().lock();
        try {
            return Optional.ofNullable(testCaseIndex.get(id));
        } finally {
            testCaseLock.readLock().unlock();
        }
    }

    public List<TestCase> findAllTestCases() {
        return findAllTestCases(null);
    }

    /** @param projectScopeFilter optional; blank = all projects */
    public List<TestCase> findAllTestCases(String projectScopeFilter) {
        testCaseLock.readLock().lock();
        try {
            return testCaseIndex.values().stream()
                .filter(tc -> matchesProject(tc, projectScopeFilter))
                .sorted(Comparator.comparing(TestCase::getId))
                .collect(Collectors.collectingAndThen(
                    Collectors.toCollection(ArrayList::new), Collections::unmodifiableList));
        } finally {
            testCaseLock.readLock().unlock();
        }
    }

    public List<String> findDistinctProjectScopes() {
        testCaseLock.readLock().lock();
        runLock.readLock().lock();
        try {
            TreeSet<String> keys = new TreeSet<>();
            keys.addAll(registeredProjectScopes);
            for (TestCase tc : testCaseIndex.values()) {
                String k = StringUtils.trimToNull(tc.getProjectScope());
                if (k != null) {
                    keys.add(k);
                }
            }
            for (TestRun r : runIndex.values()) {
                String k = StringUtils.trimToNull(r.getProjectScope());
                if (k != null) {
                    keys.add(k);
                }
            }
            return new ArrayList<>(keys);
        } finally {
            runLock.readLock().unlock();
            testCaseLock.readLock().unlock();
        }
    }

    /** Distinct scopes plus {@code preferredScope} if non-blank (for form dropdowns). */
    public List<String> findDistinctProjectScopesIncluding(String preferredScope) {
        TreeSet<String> keys = new TreeSet<>(findDistinctProjectScopes());
        String p = StringUtils.trimToNull(preferredScope);
        if (p != null) {
            keys.add(p);
        }
        return new ArrayList<>(keys);
    }

    private static boolean matchesProject(TestCase tc, String projectFilter) {
        if (projectFilter == null || projectFilter.isBlank()) {
            return true;
        }
        return projectFilter.trim().equals(StringUtils.defaultString(tc.getProjectScope()).trim());
    }

    private static boolean matchesProject(TestRun r, String projectFilter) {
        if (projectFilter == null || projectFilter.isBlank()) {
            return true;
        }
        return projectFilter.trim().equals(StringUtils.defaultString(r.getProjectScope()).trim());
    }

    public List<TestCase> findTestCasesPaginated(int page, int pageSize,
                                                   String statusFilter, String typeFilter,
                                                   String suiteId, String query) {
        Set<String> suiteMembers = suiteMemberIds(suiteId);
        testCaseLock.readLock().lock();
        try {
            return testCaseIndex.values().stream()
                .filter(tc -> matchesTestCaseFilters(tc, statusFilter, typeFilter, suiteId, suiteMembers, query))
                .sorted(Comparator.comparing(TestCase::getId))
                .skip((long) page * pageSize)
                .limit(pageSize)
                .collect(Collectors.toList());
        } finally {
            testCaseLock.readLock().unlock();
        }
    }

    public long countTestCases(String statusFilter, String typeFilter, String suiteId, String query) {
        Set<String> suiteMembers = suiteMemberIds(suiteId);
        testCaseLock.readLock().lock();
        try {
            return testCaseIndex.values().stream()
                .filter(tc -> matchesTestCaseFilters(tc, statusFilter, typeFilter, suiteId, suiteMembers, query))
                .count();
        } finally {
            testCaseLock.readLock().unlock();
        }
    }

    /** IDs of the test cases explicitly assigned to the given suite (via {@code testCaseIds}). */
    private Set<String> suiteMemberIds(String suiteId) {
        if (suiteId == null || suiteId.isEmpty()) {
            return Collections.emptySet();
        }
        return findSuiteById(suiteId)
            .map(s -> (Set<String>) new HashSet<>(s.getTestCaseIds()))
            .orElse(Collections.emptySet());
    }

    private static boolean matchesTestCaseFilters(TestCase tc, String statusFilter, String typeFilter,
                                                  String suiteId, Set<String> suiteMembers, String query) {
        if (statusFilter != null && !statusFilter.isEmpty()
            && !tc.getLastStatus().name().equalsIgnoreCase(statusFilter)) {
            return false;
        }
        if (typeFilter != null && !typeFilter.isEmpty()
            && !tc.getType().name().equalsIgnoreCase(typeFilter)) {
            return false;
        }
        if (suiteId != null && !suiteId.isEmpty()) {
            if (!Objects.equals(tc.getParentSuiteId(), suiteId) && !suiteMembers.contains(tc.getId())) {
                return false;
            }
        }
        if (query == null || query.isEmpty()) {
            return true;
        }
        String q = query.toLowerCase(Locale.ROOT);
        if (tc.getTitle().toLowerCase(Locale.ROOT).contains(q)) {
            return true;
        }
        if (tc.getId().toLowerCase(Locale.ROOT).contains(q)) {
            return true;
        }
        return tc.getTags() != null && tc.getTags().stream()
            .anyMatch(t -> t.toLowerCase(Locale.ROOT).contains(q));
    }

    public TestCase saveTestCase(TestCase tc) {
        testCaseLock.writeLock().lock();
        try {
            testCaseIndex.put(tc.getId(), tc);
        } finally {
            testCaseLock.writeLock().unlock();
        }
        writeAsync(getTestCasesDir(), tc.getId() + ".json", tc);
        return tc;
    }

    public boolean deleteTestCase(String id) {
        testCaseLock.writeLock().lock();
        try {
            TestCase removed = testCaseIndex.remove(id);
            if (removed != null) {
                deleteFile(getTestCasesDir(), id + ".json");
                return true;
            }
            return false;
        } finally {
            testCaseLock.writeLock().unlock();
        }
    }

    // ── TestSuite CRUD ────────────────────────────────────────────────────────

    public Optional<TestSuite> findSuiteById(String id) {
        suiteLock.readLock().lock();
        try {
            return Optional.ofNullable(suiteIndex.get(id)).map(this::copySuite);
        } finally {
            suiteLock.readLock().unlock();
        }
    }

    public List<TestSuite> findAllSuites() {
        suiteLock.readLock().lock();
        try {
            return suiteIndex.values().stream()
                .map(this::copySuite)
                .collect(Collectors.collectingAndThen(
                    Collectors.toCollection(ArrayList::new), Collections::unmodifiableList));
        } finally {
            suiteLock.readLock().unlock();
        }
    }

    public List<TestSuite> findRootSuites() {
        suiteLock.readLock().lock();
        try {
            return suiteIndex.values().stream()
                .filter(TestSuite::isRoot)
                .sorted(Comparator.comparingInt(TestSuite::getSortOrder))
                .map(this::copySuite)
                .collect(Collectors.toList());
        } finally {
            suiteLock.readLock().unlock();
        }
    }

    /**
     * Stores a private snapshot of {@code suite}; later changes to the caller's instance
     * are not visible until it is saved again.
     */
    public TestSuite saveSuite(TestSuite suite) {
        TestSuite stored = copySuite(suite);
        suiteLock.writeLock().lock();
        try {
            suiteIndex.put(stored.getId(), stored);
        } finally {
            suiteLock.writeLock().unlock();
        }
        writeAsync(getSuitesDir(), stored.getId() + ".json", stored);
        return suite;
    }

    public boolean deleteSuite(String id) {
        suiteLock.writeLock().lock();
        try {
            TestSuite removed = suiteIndex.remove(id);
            if (removed != null) {
                deleteFile(getSuitesDir(), id + ".json");
                return true;
            }
            return false;
        } finally {
            suiteLock.writeLock().unlock();
        }
    }

    // ── TestRun CRUD ──────────────────────────────────────────────────────────

    /**
     * Returns a detached copy of the stored run. Callers may mutate it freely; changes only
     * become visible to other readers via {@link #saveRun(TestRun)}.
     */
    public Optional<TestRun> findRunById(String id) {
        runLock.readLock().lock();
        try {
            return Optional.ofNullable(runIndex.get(id)).map(this::copyRun);
        } finally {
            runLock.readLock().unlock();
        }
    }

    public List<TestRun> findRunsPaginated(int page, int pageSize, String jobFilter) {
        runLock.readLock().lock();
        try {
            return runIndex.values().stream()
                .filter(r -> jobFilter == null || jobFilter.isEmpty()
                    || (r.getJobName() != null && r.getJobName().equalsIgnoreCase(jobFilter)))
                .sorted(Comparator.comparing(
                    TestRun::getStartedAt,
                    Comparator.nullsLast(Comparator.naturalOrder())).reversed())
                .skip((long) page * pageSize)
                .limit(pageSize)
                .map(this::copyRun)
                .collect(Collectors.toList());
        } finally {
            runLock.readLock().unlock();
        }
    }

    public List<TestRun> findRecentRuns(int limit) {
        return findRecentRuns(limit, null);
    }

    /** @param projectScopeFilter optional; blank = all projects */
    public List<TestRun> findRecentRuns(int limit, String projectScopeFilter) {
        runLock.readLock().lock();
        try {
            return runIndex.values().stream()
                .filter(r -> matchesProject(r, projectScopeFilter))
                .sorted(Comparator.comparing(
                    TestRun::getStartedAt,
                    Comparator.nullsLast(Comparator.naturalOrder())).reversed())
                .limit(limit)
                .map(this::copyRun)
                .collect(Collectors.toList());
        } finally {
            runLock.readLock().unlock();
        }
    }

    /**
     * Sums {@link TestCaseResult#getDurationMs()} in {@code run} for results whose {@link TestCase}
     * is typed {@link TestCase.TestCaseType#AUTOMATED} only (manual/other types are ignored).
     * Dashboard chart is labelled accordingly — not total run or job wall time.
     */
    public long sumAutomatedDurationMsForRun(TestRun run) {
        if (run == null) {
            return 0L;
        }
        long sum = 0L;
        testCaseLock.readLock().lock();
        try {
            for (TestCaseResult r : run.getResults()) {
                if (r == null) continue;
                TestCase tc = testCaseIndex.get(r.getTestCaseId());
                if (tc == null) continue;
                if (tc.getType() != TestCase.TestCaseType.AUTOMATED) continue;
                sum += Math.max(0L, r.getDurationMs());
            }
            return sum;
        } finally {
            testCaseLock.readLock().unlock();
        }
    }

    /**
     * Stores a private snapshot of {@code run}; later changes to the caller's instance
     * are not visible until it is saved again.
     */
    public TestRun saveRun(TestRun run) {
        TestRun stored = copyRun(run);
        runLock.writeLock().lock();
        try {
            runIndex.put(stored.getId(), stored);
        } finally {
            runLock.writeLock().unlock();
        }
        // Runs must persist before the next HTTP read; async writes can race reloads in CI.
        writeSync(getRunsDir(), stored.getId() + ".json", stored);
        return run;
    }

    /** Deletes a test run from the index and removes its persisted JSON file. */
    public boolean deleteRun(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        runLock.writeLock().lock();
        try {
            TestRun removed = runIndex.remove(id.trim());
            if (removed != null) {
                deleteFile(getRunsDir(), id.trim() + ".json");
                JtmAttachmentStore.deleteRun(id.trim());
                return true;
            }
            return false;
        } finally {
            runLock.writeLock().unlock();
        }
    }

    // ── Audit Log ─────────────────────────────────────────────────────────────

    public void appendAuditEntry(AuditEntry entry) {
        Runnable task = () -> {
            try {
                String month = entry.getTimestamp().toString().substring(0, 7);
                File auditDir = new File(getAuditDir(), month);
                String day = entry.getTimestamp().toString().substring(0, 10);
                File auditFile = new File(auditDir, "audit-" + day + ".jsonl");
                if (!auditDir.exists() && !auditDir.mkdirs()) {
                    LOG.log(Level.WARNING, "[JTM] Failed to create audit directory: {0}", auditDir.getAbsolutePath());
                    return;
                }

                String line = objectMapper.writeValueAsString(entry) + "\n";
                Files.write(auditFile.toPath(), line.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                LOG.log(Level.WARNING, "[JTM] Failed to write audit entry", e);
            }
        };
        try {
            ensureWriteExecutor().submit(task);
        } catch (RejectedExecutionException ex) {
            // Can happen in tests when a prior Jenkins instance already shut this executor down.
            LOG.log(Level.FINE, "[JTM] Audit writer executor was shut down, recreating", ex);
            ensureWriteExecutor().submit(task);
        }
    }

    // ── Statistics ────────────────────────────────────────────────────────────

    public Map<String, Long> getStatusCounts() {
        return getStatusCounts(null);
    }

    /** @param projectScopeFilter optional; blank = all projects */
    public Map<String, Long> getStatusCounts(String projectScopeFilter) {
        testCaseLock.readLock().lock();
        runLock.readLock().lock();
        try {
            // Status counts must only consider test cases that are linked to at least one run
            // AND have an execution timestamp (status "implemented" in a run).
            Set<String> linkedIds = findLinkedTestCaseIdsInternal(projectScopeFilter);
            java.util.function.Predicate<TestCase> visible =
                tc -> matchesProject(tc, projectScopeFilter)
                    && linkedIds.contains(tc.getId())
                    && tc.getLastRunAt() != null;

            Map<String, Long> counts = new LinkedHashMap<>();
            counts.put("PASSED", testCaseIndex.values().stream()
                .filter(visible)
                .filter(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.PASSED)
                .count());
            counts.put("FAILED", testCaseIndex.values().stream()
                .filter(visible)
                .filter(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.FAILED)
                .count());
            counts.put("BLOCKED", testCaseIndex.values().stream()
                .filter(visible)
                .filter(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.BLOCKED)
                .count());
            counts.put("SKIPPED", testCaseIndex.values().stream()
                .filter(visible)
                .filter(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.SKIPPED)
                .count());
            counts.put("FALSE_POSITIVE", testCaseIndex.values().stream()
                .filter(visible)
                .filter(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.FALSE_POSITIVE)
                .count());
            counts.put("PENDING", testCaseIndex.values().stream()
                .filter(visible)
                .filter(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.PENDING)
                .count());

            long total = testCaseIndex.values().stream()
                .filter(visible)
                .count();
            counts.put("TOTAL", total);
            return counts;
        } finally {
            runLock.readLock().unlock();
            testCaseLock.readLock().unlock();
        }
    }

    public double getOverallPassRate() {
        return getOverallPassRate(null);
    }

    public double getOverallPassRate(String projectScopeFilter) {
        testCaseLock.readLock().lock();
        runLock.readLock().lock();
        try {
            Set<String> linkedIds = findLinkedTestCaseIdsInternal(projectScopeFilter);
            java.util.function.Predicate<TestCase> visible =
                tc -> matchesProject(tc, projectScopeFilter)
                    && linkedIds.contains(tc.getId())
                    && tc.getLastRunAt() != null;

            long total = testCaseIndex.values().stream()
                .filter(visible)
                .count();
            if (total == 0) return 0.0;
            long ok = testCaseIndex.values().stream()
                .filter(visible)
                .filter(tc -> tc.getLastStatus() == TestCase.TestCaseStatus.PASSED
                    || tc.getLastStatus() == TestCase.TestCaseStatus.FALSE_POSITIVE)
                .count();
            return (double) ok / total * 100.0;
        } finally {
            runLock.readLock().unlock();
            testCaseLock.readLock().unlock();
        }
    }

    /**
     * Groups runs by Jenkins job (or by run id when {@link TestRun#getJobName()} is blank)
     * and aggregates status counts from each job's most recent run only.
     *
     * <p>When a run has {@link TestRun#getLinkedTestCaseIds() linked test cases}, counts follow
     * the same scope as {@link TestRun#getPassRate()}: one slot per linked id, using
     * {@link TestRun#getResultFor(String)} (missing entry → {@link TestCaseResult.TestResultStatus#PENDING}).
     * Otherwise falls back to iterating {@link TestRun#getResults()} (pipeline-only / legacy runs).
     */
    public Map<String, Long> getLatestRunStatusCounts(String projectScopeFilter) {
        runLock.readLock().lock();
        try {
            Comparator<TestRun> byRecency = Comparator
                .comparing(TestRun::getStartedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(TestRun::getBuildNumber)
                .thenComparing(TestRun::getId);
            Map<String, TestRun> best = new HashMap<>();
            for (TestRun r : runIndex.values()) {
                if (!matchesProject(r, projectScopeFilter)) {
                    continue;
                }
                String key = jobKey(r);
                TestRun existing = best.get(key);
                if (existing == null || byRecency.compare(r, existing) > 0) {
                    best.put(key, r);
                }
            }
            long passed = 0L;
            long failed = 0L;
            long blocked = 0L;
            long pending = 0L;
            long skipped = 0L;
            long falsePositive = 0L;
            for (TestRun r : best.values()) {
                List<String> linked = r.getLinkedTestCaseIds();
                if (linked != null && !linked.isEmpty()) {
                    LinkedHashSet<String> ids = new LinkedHashSet<>(linked);
                    for (String caseId : ids) {
                        TestCaseResult.TestResultStatus s = r.getResultFor(caseId)
                            .map(TestCaseResult::getStatus)
                            .orElse(TestCaseResult.TestResultStatus.PENDING);
                        if (s == null) {
                            s = TestCaseResult.TestResultStatus.PENDING;
                        }
                        switch (s) {
                            case PASSED: passed++; break;
                            case FAILED: failed++; break;
                            case BLOCKED: blocked++; break;
                            case PENDING: pending++; break;
                            case SKIPPED: skipped++; break;
                            case FALSE_POSITIVE: falsePositive++; break;
                            default: break;
                        }
                    }
                } else {
                    for (TestCaseResult res : r.getResults()) {
                        if (res.getStatus() == null) {
                            continue;
                        }
                        switch (res.getStatus()) {
                            case PASSED: passed++; break;
                            case FAILED: failed++; break;
                            case BLOCKED: blocked++; break;
                            case PENDING: pending++; break;
                            case SKIPPED: skipped++; break;
                            case FALSE_POSITIVE: falsePositive++; break;
                            default: break;
                        }
                    }
                }
            }
            Map<String, Long> counts = new LinkedHashMap<>();
            counts.put("PASSED", passed);
            counts.put("FAILED", failed);
            counts.put("BLOCKED", blocked);
            counts.put("FALSE_POSITIVE", falsePositive);
            counts.put("PENDING", pending);
            counts.put("SKIPPED", skipped);
            long total = passed + failed + blocked + falsePositive + pending + skipped;
            counts.put("TOTAL", total);
            return counts;
        } finally {
            runLock.readLock().unlock();
        }
    }

    /**
     * Pass rate (0–100) from {@link #getLatestRunStatusCounts(String)} — latest run per job only.
     */
    public double getLatestRunsPassRate(String projectScopeFilter) {
        Map<String, Long> c = getLatestRunStatusCounts(projectScopeFilter);
        long total = c.getOrDefault("TOTAL", 0L);
        if (total == 0) {
            return 0.0;
        }
        long ok = c.getOrDefault("PASSED", 0L) + c.getOrDefault("FALSE_POSITIVE", 0L);
        return (double) ok / total * 100.0;
    }

    /**
     * Runs with a start time, oldest→newest; if there are more than {@code maxPoints},
     * keeps the {@code maxPoints} most recent.
     */
    public List<TestRun> findFailureTrendRuns(String projectScopeFilter, int maxPoints) {
        runLock.readLock().lock();
        try {
            List<TestRun> list = runIndex.values().stream()
                .filter(r -> matchesProject(r, projectScopeFilter))
                .filter(r -> r.getStartedAt() != null)
                .sorted(Comparator.comparing(TestRun::getStartedAt))
                .map(this::copyRun)
                .collect(Collectors.toList());
            if (list.size() > maxPoints) {
                return new ArrayList<>(list.subList(list.size() - maxPoints, list.size()));
            }
            return new ArrayList<>(list);
        } finally {
            runLock.readLock().unlock();
        }
    }

    private static String jobKey(TestRun r) {
        String j = r.getJobName();
        if (j != null && !j.isBlank()) {
            return j.trim();
        }
        return "__run__:" + r.getId();
    }

    /**
     * @implNote Must be called with {@link #runLock} already held (read lock).
     */
    private Set<String> findLinkedTestCaseIdsInternal(String projectScopeFilter) {
        Set<String> out = new java.util.HashSet<>();
        for (TestRun r : runIndex.values()) {
            if (!matchesProject(r, projectScopeFilter)) {
                continue;
            }
            List<String> ids = r.getLinkedTestCaseIds();
            if (ids == null || ids.isEmpty()) {
                continue;
            }
            out.addAll(ids);
        }
        return out;
    }

    /**
     * Finds all test case ids currently linked to at least one {@link TestRun}.
     *
     * <p>Intended for UI visibility decisions ("status only exists once a test case was linked
     * and a run set its result").</p>
     */
    public Set<String> findLinkedTestCaseIds(String projectScopeFilter) {
        runLock.readLock().lock();
        try {
            return java.util.Collections.unmodifiableSet(findLinkedTestCaseIdsInternal(projectScopeFilter));
        } finally {
            runLock.readLock().unlock();
        }
    }

    public List<TestCase> getFlakyTests(int limit) {
        return getFlakyTests(limit, null);
    }

    public List<TestCase> getFlakyTests(int limit, String projectScopeFilter) {
        testCaseLock.readLock().lock();
        try {
            return testCaseIndex.values().stream()
                .filter(tc -> matchesProject(tc, projectScopeFilter))
                .filter(TestCase::isFlaky)
                .sorted(Comparator.comparingInt(TestCase::getFlakyScore).reversed())
                .limit(limit)
                .collect(Collectors.toList());
        } finally {
            testCaseLock.readLock().unlock();
        }
    }

    // ── Private Helpers ───────────────────────────────────────────────────────

    /*
     * Indexed runs and suites are never handed out or mutated in place: saves store a deep copy
     * and reads return deep copies, so a request rendering a run cannot observe (or trip over,
     * e.g. ConcurrentModificationException) a concurrent update. The copy uses the persisted
     * JSON form, i.e. exactly what a reload from disk produces.
     */
    private TestRun copyRun(TestRun run) {
        return deepCopy(run, TestRun.class);
    }

    private TestSuite copySuite(TestSuite suite) {
        return deepCopy(suite, TestSuite.class);
    }

    private <T> T deepCopy(T value, Class<T> type) {
        try {
            return objectMapper.readValue(objectMapper.writeValueAsBytes(value), type);
        } catch (IOException e) {
            throw new UncheckedIOException("[JTM] Failed to copy " + type.getSimpleName(), e);
        }
    }

    private void writeSync(File dir, String filename, Object data) {
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                LOG.log(Level.SEVERE, "[JTM] Failed to create persistence directory: {0}", dir.getAbsolutePath());
                return;
            }
            File target = new File(dir, filename);
            File temp = new File(dir, filename + ".tmp");
            objectMapper.writeValue(temp, data);
            Files.move(temp.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.log(Level.SEVERE, "[JTM] Failed to persist " + filename, e);
        }
    }

    private void writeAsync(File dir, String filename, Object data) {
        Runnable task = () -> writeSync(dir, filename, data);
        try {
            ensureWriteExecutor().submit(task);
        } catch (RejectedExecutionException ex) {
            LOG.log(Level.FINE, "[JTM] Async writer rejected task, recreating", ex);
            ensureWriteExecutor().submit(task);
        }
    }

    private void deleteFile(File dir, String filename) {
        Runnable task = () -> {
            File f = new File(dir, filename);
            if (f.exists() && !f.delete()) {
                LOG.warning("[JTM] Failed to delete " + f.getAbsolutePath());
            }
        };
        try {
            ensureWriteExecutor().submit(task);
        } catch (RejectedExecutionException ex) {
            LOG.log(Level.FINE, "[JTM] Async delete rejected task, recreating", ex);
            ensureWriteExecutor().submit(task);
        }
    }

    /**
     * Clears all in-memory indexes and deletes persisted JSON under {@code jtm/} (test cases, suites, runs).
     * Audit files are not removed. Requires external synchronization if writes are pending.
     */
    public void resetAllData() {
        testCaseLock.writeLock().lock();
        try {
            testCaseIndex.clear();
            deleteAllJsonFilesSync(getTestCasesDir());
        } finally {
            testCaseLock.writeLock().unlock();
        }
        suiteLock.writeLock().lock();
        try {
            suiteIndex.clear();
            deleteAllJsonFilesSync(getSuitesDir());
        } finally {
            suiteLock.writeLock().unlock();
        }
        runLock.writeLock().lock();
        try {
            runIndex.clear();
            deleteAllJsonFilesSync(getRunsDir());
            JtmAttachmentStore.deleteAll();
        } finally {
            runLock.writeLock().unlock();
        }
        synchronized (registryLock) {
            registeredProjectScopes.clear();
            File reg = getProjectRegistryFile();
            if (reg.exists() && !reg.delete()) {
                LOG.log(Level.WARNING, "[JTM] Could not delete project registry file");
            }
        }
        synchronized (this) {
            counters.clear();
            File countersFile = new File(getJtmDir(), ID_COUNTERS_FILE);
            if (countersFile.exists() && !countersFile.delete()) {
                LOG.log(Level.WARNING, "[JTM] Could not delete id counters file");
            }
        }
        LOG.warning("[JTM] All test management data was reset (empty store).");
    }

    /**
     * Flushes pending writes and rebuilds all in-memory state from disk, as after a Jenkins restart.
     * Visible for testing.
     */
    void reloadFromDisk() {
        shutdown();
        testCaseLock.writeLock().lock();
        suiteLock.writeLock().lock();
        runLock.writeLock().lock();
        try {
            testCaseIndex.clear();
            suiteIndex.clear();
            runIndex.clear();
            registeredProjectScopes.clear();
            counters.clear();
            loadAll();
        } finally {
            runLock.writeLock().unlock();
            suiteLock.writeLock().unlock();
            testCaseLock.writeLock().unlock();
        }
    }

    private void deleteAllJsonFilesSync(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (!f.delete()) {
                LOG.warning("[JTM] Could not delete " + f.getAbsolutePath());
            }
        }
    }

    /**
     * Graceful shutdown — flush pending writes.
     */
    public void shutdown() {
        ExecutorService exec = writeExecutor;
        if (exec == null) {
            return;
        }
        exec.shutdown();
        try {
            if (!exec.awaitTermination(10, TimeUnit.SECONDS)) {
                exec.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
