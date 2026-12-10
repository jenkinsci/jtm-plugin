package io.jenkins.plugins.jtm.ui.actions;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.domain.TestSuite;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.StaplerResponse2;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only JSON views of runs for clients outside the Jelly UI (e.g. the 3D
 * facility): {@code GET /jtm/runs/json} and {@code GET /jtm/runs/{id}/json}.
 * Results carry what a client needs without further calls: test case title,
 * a group (suite, else project), previous results of the same job and the
 * failure analysis.
 */
final class RunJson {

    /** Previous runs of the same job searched for the per-test history. */
    static final int HISTORY_RUNS = 5;
    static final String DEFAULT_GROUP = "Tests";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private RunJson() {}

    static Map<String, Object> summary(TestRun run) {
        Map<String, Object> m = header(run);
        m.put("counts", counts(run.getResults()));
        return m;
    }

    static Map<String, Object> detail(TestRun run, JtmStore store) {
        Map<String, Object> m = header(run);
        m.put("commitId", run.getCommitId());
        m.put("counts", counts(run.getResults()));

        Map<String, List<Map<String, Object>>> history = history(run, store);
        Map<String, String> suiteOf = suiteNamesByTestCase(store);
        List<Map<String, Object>> results = new ArrayList<>();
        for (TestCaseResult r : run.getResults()) {
            if (StringUtils.isBlank(r.getTestCaseId())) {
                continue; // e.g. posted through the API without an id: nothing a client can address
            }
            Optional<TestCase> tc = store.findTestCaseById(r.getTestCaseId());
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("testCaseId", r.getTestCaseId());
            x.put("title", tc.map(TestCase::getTitle).filter(StringUtils::isNotBlank).orElse(r.getTestCaseId()));
            x.put("group", group(r.getTestCaseId(), tc.orElse(null), store, suiteOf));
            x.put("tags", tc.map(TestCase::getTags).orElse(List.of()));
            x.put("status", r.getStatus() == null ? null : r.getStatus().name());
            x.put("durationMs", r.getDurationMs());
            x.put("errorMessage", r.getErrorMessage());
            x.put("stackTrace", r.getStackTrace());
            x.put("attachmentUrl", r.getAttachmentUrl());
            x.put("systemOut", r.getSystemOut());
            x.put("systemErr", r.getSystemErr());
            List<Map<String, Object>> files = new ArrayList<>();
            for (var a : r.getAttachments()) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", a.getName());
                f.put("url", "runs/" + run.getId() + "/attachment/" + r.getTestCaseId() + "/" + a.getFile());
                f.put("type", a.isImage() ? "image" : "log");
                f.put("size", a.getSize());
                files.add(f);
            }
            x.put("attachments", files);
            x.put("comment", r.getComment());
            x.put("triageState", r.getTriageStateOrDefault().name());
            x.put("triageNote", r.getTriageNote());
            x.put("triageBy", r.getTriageBy());
            x.put("triageAt", iso(r.getTriageAt()));
            x.put("history", history.getOrDefault(r.getTestCaseId(), List.of()));
            results.add(x);
        }
        m.put("results", results);
        return m;
    }

    static void write(StaplerResponse2 rsp, Object body) throws IOException {
        rsp.setStatus(200);
        rsp.setContentType("application/json;charset=UTF-8");
        rsp.setHeader("Cache-Control", "no-store");
        rsp.getOutputStream().write(MAPPER.writeValueAsBytes(body));
    }

    /** Title and group of a result as in {@link #detail}, for other views of the same run. */
    static String[] label(String testCaseId, JtmStore store, Map<String, String> suiteOf) {
        Optional<TestCase> tc = store.findTestCaseById(testCaseId);
        return new String[] {
            tc.map(TestCase::getTitle).filter(StringUtils::isNotBlank).orElse(testCaseId),
            group(testCaseId, tc.orElse(null), store, suiteOf),
        };
    }

    static Map<String, String> suiteNames(JtmStore store) {
        return suiteNamesByTestCase(store);
    }

    private static Map<String, Object> header(TestRun run) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", run.getId());
        m.put("name", StringUtils.defaultIfBlank(run.getName(), run.getId()));
        m.put("jobName", run.getJobName());
        m.put("buildNumber", run.getBuildNumber());
        m.put("branch", run.getBranch());
        m.put("environment", run.getEnvironment());
        m.put("status", run.getStatus() == null ? null : run.getStatus().name());
        m.put("startedAt", iso(run.getStartedAt()));
        m.put("finishedAt", iso(run.getFinishedAt()));
        return m;
    }

    /** Same buckets as the facility: false positives count as passed, blocked as failed. */
    static Map<String, Integer> counts(List<TestCaseResult> results) {
        int passed = 0, failed = 0, skipped = 0, pending = 0;
        for (TestCaseResult r : results) {
            TestCaseResult.TestResultStatus s = r.getStatus();
            if (s == TestCaseResult.TestResultStatus.PASSED || s == TestCaseResult.TestResultStatus.FALSE_POSITIVE) passed++;
            else if (r.isFailure()) failed++;
            else if (s == TestCaseResult.TestResultStatus.SKIPPED) skipped++;
            else pending++;
        }
        Map<String, Integer> c = new LinkedHashMap<>();
        c.put("total", results.size());
        c.put("passed", passed);
        c.put("failed", failed);
        c.put("skipped", skipped);
        c.put("pending", pending);
        return c;
    }

    /** Suite of the test case, else its project (JUnit import: the testsuite, usually the class). */
    private static String group(String testCaseId, TestCase tc, JtmStore store, Map<String, String> suiteOf) {
        String suite = suiteOf.get(testCaseId);
        if (StringUtils.isNotBlank(suite)) {
            return suite;
        }
        if (tc == null) {
            return DEFAULT_GROUP;
        }
        if (StringUtils.isNotBlank(tc.getParentSuiteId())) {
            String name = store.findSuiteById(tc.getParentSuiteId()).map(TestSuite::getName).orElse("");
            if (StringUtils.isNotBlank(name)) {
                return name;
            }
        }
        return StringUtils.defaultIfBlank(tc.getProjectScope(), DEFAULT_GROUP);
    }

    /** testCaseId → name of the (first) suite that contains it. */
    private static Map<String, String> suiteNamesByTestCase(JtmStore store) {
        Map<String, String> out = new HashMap<>();
        for (TestSuite s : store.findAllSuites()) {
            if (s.getTestCaseIds() == null || StringUtils.isBlank(s.getName())) continue;
            for (String id : s.getTestCaseIds()) {
                out.putIfAbsent(id, s.getName());
            }
        }
        return out;
    }

    /** testCaseId → results in the previous runs of the same job, newest first. */
    private static Map<String, List<Map<String, Object>>> history(TestRun run, JtmStore store) {
        Map<String, List<Map<String, Object>>> out = new HashMap<>();
        if (StringUtils.isBlank(run.getJobName())) {
            return out;
        }
        List<TestRun> earlier = store.findRunsPaginated(0, HISTORY_RUNS * 4, run.getJobName()).stream()
            .filter(r -> !r.getId().equals(run.getId()))
            .filter(r -> isEarlier(r, run))
            .limit(HISTORY_RUNS)
            .toList();
        for (TestRun prev : earlier) {
            for (TestCaseResult r : prev.getResults()) {
                if (r.getStatus() == null || r.getTestCaseId() == null) continue;
                Map<String, Object> h = new LinkedHashMap<>();
                h.put("buildNumber", prev.getBuildNumber());
                h.put("status", r.getStatus().name());
                out.computeIfAbsent(r.getTestCaseId(), k -> new ArrayList<>()).add(h);
            }
        }
        return out;
    }

    private static boolean isEarlier(TestRun candidate, TestRun run) {
        if (candidate.getBuildNumber() > 0 && run.getBuildNumber() > 0) {
            return candidate.getBuildNumber() < run.getBuildNumber();
        }
        Instant a = candidate.getStartedAt();
        Instant b = run.getStartedAt();
        return a != null && b != null && a.isBefore(b);
    }

    private static String iso(Instant t) {
        return t == null ? null : t.toString();
    }
}
