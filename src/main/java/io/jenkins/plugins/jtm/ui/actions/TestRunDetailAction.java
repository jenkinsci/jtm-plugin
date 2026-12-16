package io.jenkins.plugins.jtm.ui.actions;

import hudson.model.Action;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestStep;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.export.ExportRow;
import io.jenkins.plugins.jtm.export.JtmExportBrandingStore;
import io.jenkins.plugins.jtm.export.TestRunExportService;
import io.jenkins.plugins.jtm.persistence.JtmAttachmentStore;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import io.jenkins.plugins.jtm.security.JtmPermissions;
import jenkins.security.stapler.StaplerAccessibleType;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.interceptor.RequirePOST;
import org.kohsuke.stapler.verb.GET;
import org.kohsuke.stapler.verb.POST;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.NoSuchElementException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Detail view/action for a single test run.
 * Must be public for reliable Stapler/Jelly property resolution.
 */
public final class TestRunDetailAction implements Action {
    /** Only the id is kept; never hold a stale {@link TestRun} instance (Jelly may read fields directly). */
    private final String runId;

    public TestRunDetailAction(TestRun r) {
        this.runId = Objects.requireNonNull(r.getId());
    }

    @Override public String getIconFileName()  { return null; }
    @Override public String getDisplayName()   { return currentRun().getName(); }
    @Override public String getUrlName()       { return runId; }

    /** Job URL relative to the Jenkins root, or null when the job does not exist (see {@link JobLinks}). */
    public String getJobUrl(String jobName) { return JobLinks.url(jobName); }

    public TestRun getTestRun() { return currentRun(); }

    /** Test case picker for “link result” form (same data as list page). */
    public List<TestCase> getTestCasesForPicker() {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        return TestCaseService.get().findAll();
    }

    public List<RunLinkedCaseRow> getLinkedCaseRows() {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        TestRun run = currentRun();
        List<RunLinkedCaseRow> rows = new ArrayList<>();
        for (String id : run.getLinkedTestCaseIds()) {
            Optional<TestCase> tc = TestCaseService.get().findById(id);
            String title = tc.map(TestCase::getTitle).orElse("(deleted test case)");
            List<TestStep> steps = tc.map(TestCase::getSteps).orElse(List.of());
            TestCaseResult res = run.getResultFor(id).orElse(null);
            rows.add(new RunLinkedCaseRow(id, title, res, steps));
        }
        return rows;
    }

    /** Jelly-safe count for linked matrix visibility. */
    public int getLinkedCaseRowsCount() {
        return getLinkedCaseRows().size();
    }

    public String getProjectUrlQuery() {
        return JtmProjectFilter.urlQueryParam();
    }

    public List<String> getStepStatusOptions() {
        List<String> out = new ArrayList<>();
        for (TestStep.StepStatus s : TestStep.StepStatus.values()) {
            out.add(s.name());
        }
        return out;
    }

    /** Jelly-safe preformatted pass rate for the summary card. */
    public String getPassRateLabel() {
        return String.format(Locale.ROOT, "%.1f", currentRun().getPassRate());
    }

    /** Options for the per-case overall result dropdown (same order as before). */
    public List<String> getOverallResultOptions() {
        List<String> out = new ArrayList<>();
        for (TestCaseResult.TestResultStatus s : TestCaseResult.TestResultStatus.values()) {
            out.add(s.name());
        }
        return out;
    }

    /** Existing Jenkins users for assignee dropdowns. */
    public List<UserChoice> getJenkinsUserChoices() {
        List<UserChoice> out = new ArrayList<>();
        for (hudson.model.User u : hudson.model.User.getAll()) {
            if (u == null || u.getId() == null || u.getId().isBlank()) {
                continue;
            }
            // Internal Jenkins pseudo-user — not useful as a human assignee.
            if ("SYSTEM".equals(u.getId())) {
                continue;
            }
            out.add(new UserChoice(u.getId(), u.getDisplayName()));
        }
        out.sort((a, b) -> a.label.compareToIgnoreCase(b.label));
        return out;
    }

    /** Test cases not yet linked — for “add to run” checkboxes. */
    public List<TestCase> getTestCasesNotYetLinked() {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        Set<String> linked = new HashSet<>(currentRun().getLinkedTestCaseIds());
        List<TestCase> out = new ArrayList<>();
        for (TestCase tc : TestCaseService.get().findAll()) {
            if (!linked.contains(tc.getId())) {
                out.add(tc);
            }
        }
        return out;
    }

    public int getTestCasesNotYetLinkedCount() {
        return getTestCasesNotYetLinked().size();
    }

    /** Used by run-detail JS to keep step assignment in sync with the current user. */
    public String getCurrentUserId() {
        return runDetailCurrentUser();
    }

    /** Unlinking cases and deleting the run need Execute; hides the buttons otherwise. */
    public boolean canExecute() {
        return JtmPermissions.hasPermission(JtmPermissions.TEST_EXECUTE);
    }

    /** Export branding is configured by admins only. */
    public boolean canAdmin() {
        return JtmPermissions.hasPermission(JtmPermissions.TEST_ADMIN);
    }

    /**
     * POST …/runs/{id}/export — download a self-contained HTML or PDF report
     * (optional company logo from {@link JtmExportBrandingStore}, configured once under {@code /jtm/exportBranding}).
     */
    @RequirePOST
    public void doExport(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        String format = StringUtils.defaultString(req.getParameter("format")).toLowerCase(Locale.ROOT);
        if (!"html".equals(format) && !"pdf".equals(format)) {
            format = "html";
        }
        TestRun run = currentRun();
        List<ExportRow> rows = TestRunExportService.buildRows(run);
        JtmExportBrandingStore brand = JtmExportBrandingStore.get();
        java.util.Optional<byte[]> logo = brand.readLogoBytes();
        java.util.Optional<String> mime = brand.getLogoMimeType();
        String safe = run.getId().replaceAll("[^a-zA-Z0-9._-]", "_");
        if ("pdf".equals(format)) {
            try {
                byte[] pdf = TestRunExportService.buildPdf(run, rows, logo, mime);
                rsp.setContentType("application/pdf");
                rsp.addHeader("Content-Disposition", "attachment; filename=\"" + safe + "-report.pdf\"");
                rsp.getOutputStream().write(pdf);
            } catch (RuntimeException e) {
                rsp.sendError(500, "PDF export failed");
            }
        } else {
            byte[] html = TestRunExportService.buildHtml(run, rows, logo, mime);
            rsp.setContentType("text/html;charset=UTF-8");
            rsp.addHeader("Content-Disposition", "attachment; filename=\"" + safe + "-report.html\"");
            rsp.getOutputStream().write(html);
        }
    }

    /** POST …/runs/{id}/removeLinked — remove a test case from this run’s scope. */
    @POST
    public void doRemoveLinked(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        String caseId = trimToNull(req.getParameter("testCaseId"));
        if (caseId != null) {
            TestRunService.get().removeLinkedTestCase(runId, caseId, runDetailCurrentUser());
        }
        rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
    }

    /** POST …/runs/{id}/deleteRun — delete this test run. */
    @POST
    public void doDeleteRun(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        String id = runId;
        TestRunService.get().deleteRun(id, runDetailCurrentUser());
        rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + JtmProjectFilter.urlQueryParam());
    }

    /** POST …/runs/{id}/addLinked — add more test cases to this run’s scope. */
    @POST
    public void doAddLinked(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        List<String> ids = new ArrayList<>();
        String[] raw = req.getParameterValues("linkedTestCaseId");
        if (raw != null) {
            for (String s : raw) {
                if (s != null && !s.isBlank()) {
                    ids.add(s.trim());
                }
            }
        }
        TestRunService.get().appendLinkedTestCases(runId, ids, runDetailCurrentUser());
        rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
    }

    /** POST …/runs/{id}/addResult — attach a test case result to this run. */
    @POST
    public void doAddResult(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        TestRun latestRun = TestRunService.get().getByIdOrThrow(runId);
        String caseId = trimToNull(req.getParameter("testCaseId"));
        String statusStr = trimToNull(req.getParameter("resultStatus"));
        if (caseId == null || statusStr == null) {
            rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
            return;
        }
        if (!latestRun.getLinkedTestCaseIds().isEmpty()
            && !latestRun.getLinkedTestCaseIds().contains(caseId)) {
            rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
            return;
        }
        TestCaseResult.TestResultStatus st;
        try {
            st = TestCaseResult.TestResultStatus.valueOf(statusStr.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            // invalid enum
            rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
            return;
        }
        String user = runDetailCurrentUser();
        String rawAssign = req.getParameter("assignedTo");
        String caseComment = req.getParameterMap().containsKey("caseComment")
            ? StringUtils.defaultString(req.getParameter("caseComment")) : null;
        // Read, change and write under the run lock so parallel requests cannot lose an update.
        TestRunService.get().updateResult(runId, caseId, prev -> {
            TestCaseResult result = new TestCaseResult(caseId, st, 0L);
            result.setExecutedBy(user);
            if (prev != null) {
                result.copyExecutionDetailsFrom(prev);
                result.setStepStatuses(new ArrayList<>(prev.getStepStatuses()));
                result.setStepComments(new ArrayList<>(prev.getStepComments()));
            }
            if (rawAssign != null) {
                result.setAssignedTo(trimToNull(rawAssign));
            } else if (prev != null) {
                result.setAssignedTo(prev.getAssignedTo());
            }
            if (caseComment != null) {
                result.setComment(caseComment);
            } else if (prev != null) {
                result.setComment(prev.getComment());
            }
            return result;
        }, true);
        rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
    }

    /** Triage options for the analysis dropdown. */
    public List<String> getTriageOptions() {
        List<String> out = new ArrayList<>();
        for (TestCaseResult.TriageState s : TestCaseResult.TriageState.values()) {
            out.add(s.name());
        }
        return out;
    }

    /** Number of FAILED / BLOCKED results. */
    public int getFailureCount() {
        return (int) currentRun().getResults().stream().filter(TestCaseResult::isFailure).count();
    }

    /** Failures that are investigated or resolved. */
    public int getTriagedFailureCount() {
        return (int) currentRun().getResults().stream()
            .filter(TestCaseResult::isFailure)
            .filter(r -> r.getTriageStateOrDefault() != TestCaseResult.TriageState.NOT_INVESTIGATED)
            .count();
    }

    /** Same-error groups of this run (computed once per request). */
    private transient Map<String, List<String>> sameErrorClusters;

    private Map<String, List<String>> sameErrorClusters() {
        if (sameErrorClusters == null) {
            sameErrorClusters = io.jenkins.plugins.jtm.core.service.SameError.clusters(currentRun().getResults());
        }
        return sameErrorClusters;
    }

    /** Whether the 3D test facility is built into the plugin (shows its link). */
    public boolean isFacility3dAvailable() {
        return io.jenkins.plugins.jtm.ui.facility3d.Facility3d.isAvailable();
    }

    /** Links in the analysis note of {@code r}, shown as chips under the note. */
    public List<NoteLinks.Link> getNoteLinks(TestCaseResult r) {
        return NoteLinks.of(r == null ? null : r.getTriageNote());
    }

    /** Failures with the same error as {@code r}, itself included; 0 if it is in no group. */
    public int getSameErrorCount(TestCaseResult r) {
        List<String> ids = r == null ? null : sameErrorClusters().get(r.getTestCaseId());
        return ids == null ? 0 : ids.size();
    }

    /** Stable key of the same-error group of {@code r} on this page (first id of the group), or "". */
    public String getSameErrorGroup(TestCaseResult r) {
        List<String> ids = r == null ? null : sameErrorClusters().get(r.getTestCaseId());
        return ids == null ? "" : ids.get(0);
    }

    /** Causes to look at: a same-error group counts once. */
    public int getDistinctErrorCount() {
        return io.jenkins.plugins.jtm.core.service.SameError.distinctErrors(currentRun().getResults());
    }

    /**
     * GET …/runs/{id}/triageReport — Markdown report of the analysis, grouped by
     * error (same text as in the 3D facility). {@code ?download=1} as file.
     */
    @GET
    public void doTriageReport(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        TestRun run = currentRun();
        byte[] body = TriageReport.markdown(run, JtmStore.get(), java.time.Instant.now())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        rsp.setStatus(200);
        rsp.setContentType("text/markdown;charset=UTF-8");
        rsp.setHeader("Cache-Control", "no-store");
        if (req.getParameter("download") != null) {
            String file = ("triage-" + StringUtils.defaultIfBlank(run.getJobName(), "run") + "-" + run.getBuildNumber())
                .replaceAll("[^A-Za-z0-9._-]+", "-") + ".md";
            rsp.setHeader("Content-Disposition", "attachment; filename=\"" + file + "\"");
        }
        rsp.getOutputStream().write(body);
    }

    /**
     * POST …/runs/{id}/setTriageSameError — applies state and note of
     * {@code testCaseId} to every failure with the same error message. Answers
     * JSON with the changed results.
     */
    @POST
    public void doSetTriageSameError(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        String caseId = trimToNull(req.getParameter("testCaseId"));
        if (caseId == null) {
            rsp.sendError(400, "testCaseId missing");
            return;
        }
        List<TestCaseResult> changed;
        try {
            changed = TestRunService.get().setTriageSameError(runId, caseId, runDetailCurrentUser());
        } catch (NoSuchElementException e) {
            rsp.sendError(404, "no such result");
            return;
        } catch (IllegalStateException e) {
            rsp.sendError(409, e.getMessage());
            return;
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (TestCaseResult r : changed) {
            results.add(triageJson(r));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("results", results);
        body.put("triaged", getTriagedFailureCount());
        body.put("failures", getFailureCount());
        writeJson(rsp, body);
    }

    /**
     * POST …/runs/{id}/setTriage — analysis of one result (autosave from the
     * results table): {@code triageState} and/or {@code triageNote}; a parameter
     * that is not sent is kept. Never changes the result status. Answers JSON.
     */
    @POST
    public void doSetTriage(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        String caseId = trimToNull(req.getParameter("testCaseId"));
        if (caseId == null) {
            rsp.sendError(400, "testCaseId missing");
            return;
        }
        TestCaseResult.TriageState state = null;
        String rawState = trimToNull(req.getParameter("triageState"));
        if (rawState != null) {
            try {
                state = TestCaseResult.TriageState.parse(rawState);
            } catch (IllegalArgumentException e) {
                rsp.sendError(400, "unknown triageState");
                return;
            }
        }
        String note = req.getParameterMap().containsKey("triageNote")
            ? StringUtils.defaultString(req.getParameter("triageNote")) : null;
        TestCaseResult saved;
        try {
            saved = TestRunService.get().setTriage(runId, caseId, state, note, runDetailCurrentUser());
        } catch (NoSuchElementException e) {
            rsp.sendError(404, "no such result");
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.putAll(triageJson(saved));
        body.put("triaged", getTriagedFailureCount());
        body.put("failures", getFailureCount());
        writeJson(rsp, body);
    }

    /**
     * GET …/runs/{id}/triage — analysis of all failures (and of any other
     * result that carries one), e.g. for the 3D facility to sync with.
     */
    @GET
    public void doTriage(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        TestRun run = currentRun();
        List<Map<String, Object>> results = new ArrayList<>();
        for (TestCaseResult r : run.getResults()) {
            if (r.isFailure() || r.hasTriage()) {
                results.add(triageJson(r));
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", run.getId());
        body.put("triaged", getTriagedFailureCount());
        body.put("failures", getFailureCount());
        body.put("results", results);
        writeJson(rsp, body);
    }

    private static Map<String, Object> triageJson(TestCaseResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("testCaseId", r.getTestCaseId());
        m.put("status", r.getStatus().name());
        m.put("triageState", r.getTriageStateOrDefault().name());
        m.put("triageNote", r.getTriageNote());
        m.put("triageBy", r.getTriageBy());
        m.put("triageAt", r.getTriageAt() == null ? null : r.getTriageAt().toString());
        return m;
    }

    private static void writeJson(StaplerResponse2 rsp, Object body) throws IOException {
        RunJson.write(rsp, body);
    }

    /**
     * GET …/runs/{id}/json — the run with its results for clients outside this
     * page (e.g. the 3D facility): test case title, group, history of the same
     * job and analysis per result.
     */
    @GET
    public void doJson(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        writeJson(rsp, RunJson.detail(currentRun(), JtmStore.get()));
    }

    /**
     * GET …/runs/{id}/attachment/{testCaseId}/{file} — a screenshot or log of a
     * result, as copied by the JUnit import. Sandboxed: never runs as a page.
     * Stapler hands over each path segment as one token (no slashes in it);
     * {@link JtmAttachmentStore#find} accepts plain file names only.
     */
    public Attachments getAttachment() {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        return new Attachments(currentRun().getId());
    }

    /** {@code …/attachment/}: the results of one run. */
    @StaplerAccessibleType
    public static final class Attachments {
        private final String runId;

        Attachments(String runId) {
            this.runId = runId;
        }

        /** {@code …/attachment/{testCaseId}/}. */
        public ResultAttachments getDynamic(String testCaseId) {
            return new ResultAttachments(runId, testCaseId);
        }
    }

    /** {@code …/attachment/{testCaseId}/}: the files of one result. */
    @StaplerAccessibleType
    public static final class ResultAttachments {
        private final String runId;
        private final String testCaseId;

        ResultAttachments(String runId, String testCaseId) {
            this.runId = runId;
            this.testCaseId = testCaseId;
        }

        /** {@code …/attachment/{testCaseId}/{file}}; null (404) when there is no such file. */
        public StoredAttachment getDynamic(String file) {
            File f = JtmAttachmentStore.find(runId, testCaseId, file);
            return f == null ? null : new StoredAttachment(f);
        }
    }

    /** One stored file, served by {@link #doIndex}. */
    @StaplerAccessibleType
    public static final class StoredAttachment {
        private final File file;

        StoredAttachment(File file) {
            this.file = file;
        }

        @GET
        public void doIndex(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
            JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
            rsp.setStatus(200);
            rsp.setContentType(JtmAttachmentStore.contentType(file.getName()));
            rsp.setHeader("X-Content-Type-Options", "nosniff");
            rsp.setHeader("Content-Security-Policy", "sandbox; default-src 'none'; img-src 'self'; style-src 'unsafe-inline'");
            rsp.setHeader("Cache-Control", "private, max-age=86400");
            rsp.setContentLengthLong(file.length());
            Files.copy(file.toPath(), rsp.getOutputStream());
        }
    }

    /** "Details · 2 screenshots · output" for the collapsed details of a failure. */
    public String detailsSummary(TestCaseResult r) {
        StringBuilder sb = new StringBuilder("Details");
        int shots = r.getImageAttachments().size();
        if (shots > 0) {
            sb.append(" · ").append(shots).append(shots == 1 ? " screenshot" : " screenshots");
        }
        if (r.getSystemOut() != null || r.getSystemErr() != null) {
            sb.append(" · output");
        }
        int logs = r.getLogAttachments().size();
        if (logs > 0) {
            sb.append(" · ").append(logs).append(logs == 1 ? " log" : " logs");
        }
        return sb.toString();
    }

    /** URL of an attachment of {@code r} in this run, for the page. */
    public String attachmentUrl(TestCaseResult r, io.jenkins.plugins.jtm.core.domain.ResultAttachment a) {
        return "runs/" + runId + "/attachment/" + r.getTestCaseId() + "/" + a.getFile();
    }

    /**
     * GET …/runs/{id}/3d/ — the 3D test facility started in this run.
     */
    @GET
    public void do3d(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        io.jenkins.plugins.jtm.ui.facility3d.Facility3d.servePage(req, rsp, currentRun().getId());
    }

    /** POST …/runs/{id}/addStepResult — set all step statuses for one linked test case. */
    @POST
    public void doAddStepResult(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        TestRun latestRun = TestRunService.get().getByIdOrThrow(runId);
        String caseId = trimToNull(req.getParameter("testCaseId"));
        if (caseId == null) {
            rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
            return;
        }
        if (!latestRun.getLinkedTestCaseIds().isEmpty() && !latestRun.getLinkedTestCaseIds().contains(caseId)) {
            rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
            return;
        }

        String[] rawSteps = req.getParameterValues("stepStatus");
        Map<Integer, String> indexedRaw = new HashMap<>();
        for (Map.Entry<String, String[]> e : req.getParameterMap().entrySet()) {
            String k = e.getKey();
            if (k == null || !k.startsWith("stepStatus_")) {
                continue;
            }
            String suffix = k.substring("stepStatus_".length());
            int idx;
            try {
                idx = Integer.parseInt(suffix);
            } catch (NumberFormatException ignore) {
                continue;
            }
            String[] vals = e.getValue();
            String v = (vals != null && vals.length > 0) ? vals[vals.length - 1] : null;
            indexedRaw.put(idx, v);
        }
        List<TestStep.StepStatus> stepStatuses = new ArrayList<>();
        if (!indexedRaw.isEmpty()) {
            indexedRaw.entrySet().stream()
                .sorted(Comparator.comparingInt(Map.Entry::getKey))
                .forEach(entry -> {
                    String raw = entry.getValue();
                    if (raw == null || raw.isBlank()) {
                        stepStatuses.add(TestStep.StepStatus.NOT_RUN);
                        return;
                    }
                    try {
                        stepStatuses.add(TestStep.StepStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
                    } catch (IllegalArgumentException ex) {
                        stepStatuses.add(TestStep.StepStatus.NOT_RUN);
                    }
                });
        } else if (rawSteps != null) {
            for (String raw : rawSteps) {
                if (raw == null || raw.isBlank()) {
                    stepStatuses.add(TestStep.StepStatus.NOT_RUN);
                    continue;
                }
                try {
                    stepStatuses.add(TestStep.StepStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException e) {
                    stepStatuses.add(TestStep.StepStatus.NOT_RUN);
                }
            }
        }
        if (stepStatuses.isEmpty()) {
            int tcSteps = TestCaseService.get().findById(caseId).map(tc -> tc.getSteps().size()).orElse(0);
            for (int i = 0; i < tcSteps; i++) {
                stepStatuses.add(TestStep.StepStatus.NOT_RUN);
            }
        }

        TestCaseResult.TestResultStatus overall = aggregateStepStatus(stepStatuses);
        String user = runDetailCurrentUser();
        // Read, change and write under the run lock so parallel requests cannot lose an update.
        TestRunService.get().updateResult(runId, caseId, prev -> {
            TestCaseResult result = new TestCaseResult(caseId, overall, 0L);
            result.setExecutedBy(user);
            result.setStepStatuses(stepStatuses);
            result.setStepComments(mergeStepCommentsFromRequest(req, stepStatuses.size(), prev));
            if (prev != null) {
                result.copyExecutionDetailsFrom(prev);
                result.setComment(prev.getComment());
            }
            // When steps are set in a run, the step assignment should jump to the current user.
            result.setAssignedTo(user);
            return result;
        }, true);
        boolean ajax = "1".equals(req.getParameter("ajax"))
            || "XMLHttpRequest".equalsIgnoreCase(req.getHeader("X-Requested-With"));
        if (ajax) {
            rsp.setStatus(200);
            return;
        }
        rsp.sendRedirect2(req.getContextPath() + "/jtm/runs/" + runId + "/");
    }

    /** POST …/runs/{id}/setStepStatus — autosave one step status in-place (no redirect). */
    @POST
    public void doSetStepStatus(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        TestRun latestRun = TestRunService.get().getByIdOrThrow(runId);
        String caseId = trimToNull(req.getParameter("testCaseId"));
        String stepIndexRaw = trimToNull(req.getParameter("stepIndex"));
        String stepStatusRaw = trimToNull(req.getParameter("stepStatus"));
        if (caseId == null || stepIndexRaw == null || stepStatusRaw == null) {
            rsp.setStatus(400);
            return;
        }
        if (!latestRun.getLinkedTestCaseIds().isEmpty() && !latestRun.getLinkedTestCaseIds().contains(caseId)) {
            rsp.setStatus(404);
            return;
        }
        int idx;
        try {
            idx = Integer.parseInt(stepIndexRaw);
        } catch (NumberFormatException e) {
            rsp.setStatus(400);
            return;
        }
        if (idx < 0) {
            rsp.setStatus(400);
            return;
        }
        TestStep.StepStatus st;
        try {
            st = TestStep.StepStatus.valueOf(stepStatusRaw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            st = TestStep.StepStatus.NOT_RUN;
        }

        TestStep.StepStatus newStatus = st;
        int minLen = TestCaseService.get().findById(caseId).map(tc -> tc.getSteps().size()).orElse(0);
        String stepComment = req.getParameterMap().containsKey("stepComment")
            ? StringUtils.defaultString(req.getParameter("stepComment")) : null;
        String user = runDetailCurrentUser();
        // Read, change and write under the run lock so a parallel change of another step
        // (second tab, second tester) is not overwritten with a stale snapshot.
        TestCaseResult stored = TestRunService.get().updateResult(runId, caseId, prev -> {
            List<TestStep.StepStatus> statuses = prev != null
                ? new ArrayList<>(prev.getStepStatuses()) : new ArrayList<>();
            int targetSize = Math.max(Math.max(statuses.size(), minLen), idx + 1);
            while (statuses.size() < targetSize) {
                statuses.add(TestStep.StepStatus.NOT_RUN);
            }
            statuses.set(idx, newStatus);

            List<String> comments = prev != null
                ? new ArrayList<>(prev.getStepComments()) : new ArrayList<>();
            while (comments.size() < targetSize) {
                comments.add("");
            }
            if (stepComment != null) {
                comments.set(idx, stepComment);
            }

            TestCaseResult result = new TestCaseResult(caseId, aggregateStepStatus(statuses), 0L);
            result.setExecutedBy(user);
            result.setStepStatuses(statuses);
            result.setStepComments(comments);
            if (prev != null) {
                result.copyExecutionDetailsFrom(prev);
                result.setComment(prev.getComment());
            }
            // When steps are set in a run, the step assignment should jump to the current user.
            result.setAssignedTo(user);
            return result;
        }, true);
        List<TestStep.StepStatus> saved = stored != null ? stored.getStepStatuses() : List.of();
        boolean persisted = idx < saved.size() && saved.get(idx) == st;
        String at = (idx >= 0 && idx < saved.size() && saved.get(idx) != null)
            ? saved.get(idx).name() : "NONE";
        String json = String.format(Locale.ROOT,
            "{\"ok\":%s,\"savedCount\":%d,\"idx\":%d,\"at\":\"%s\"}",
            persisted ? "true" : "false", saved.size(), idx, at);
        rsp.setStatus(200);
        rsp.setContentType("application/json;charset=UTF-8");
        rsp.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
    }

    private static TestCaseResult.TestResultStatus aggregateStepStatus(List<TestStep.StepStatus> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return TestCaseResult.TestResultStatus.PENDING;
        }
        boolean hasFailed = false;
        boolean hasBlocked = false;
        boolean hasNotRun = false;
        boolean hasFalsePositive = false;
        for (TestStep.StepStatus s : statuses) {
            TestStep.StepStatus st = s != null ? s : TestStep.StepStatus.NOT_RUN;
            if (st == TestStep.StepStatus.FAILED) {
                hasFailed = true;
            }
            if (st == TestStep.StepStatus.BLOCKED) {
                hasBlocked = true;
            }
            if (st == TestStep.StepStatus.NOT_RUN) {
                hasNotRun = true;
            }
            if (st == TestStep.StepStatus.FALSE_POSITIVE) {
                hasFalsePositive = true;
            }
        }
        if (hasFailed) {
            return TestCaseResult.TestResultStatus.FAILED;
        }
        if (hasBlocked) {
            return TestCaseResult.TestResultStatus.BLOCKED;
        }
        if (hasNotRun) {
            return TestCaseResult.TestResultStatus.PENDING;
        }
        if (hasFalsePositive) {
            return TestCaseResult.TestResultStatus.FALSE_POSITIVE;
        }
        return TestCaseResult.TestResultStatus.PASSED;
    }

    private static List<String> mergeStepCommentsFromRequest(
        StaplerRequest2 req, int size, TestCaseResult prev) {
        List<String> old = prev != null ? prev.getStepComments() : List.of();
        List<String> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            String key = "stepComment_" + i;
            String[] vals = req.getParameterValues(key);
            String v = null;
            if (vals != null && vals.length > 0) {
                v = vals[vals.length - 1];
            }
            if (v == null) {
                v = req.getParameter(key);
            }
            if (v != null) {
                out.add(v);
            } else if (i < old.size() && old.get(i) != null) {
                out.add(old.get(i));
            } else {
                out.add("");
            }
        }
        return out;
    }

    private static String runDetailCurrentUser() {
        hudson.model.User u = hudson.model.User.current();
        return u != null ? u.getId() : "anonymous";
    }

    private static String trimToNull(String s) {
        if (s == null || s.trim().isEmpty()) return null;
        return s.trim();
    }

    private TestRun currentRun() {
        return TestRunService.get().getByIdOrThrow(runId);
    }

    public static final class UserChoice {
        private final String id;
        private final String label;

        public UserChoice(String id, String displayName) {
            this.id = id;
            String d = (displayName == null || displayName.isBlank()) ? id : displayName;
            this.label = d.equals(id) ? id : (d + " (" + id + ")");
        }

        public String getId() { return id; }
        public String getLabel() { return label; }
    }
}
