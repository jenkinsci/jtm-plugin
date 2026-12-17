package io.jenkins.plugins.jtm.postbuild;

import hudson.Extension;
import hudson.EnvVars;
import hudson.FilePath;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.AbstractProject;
import hudson.model.BuildListener;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.tasks.BuildStepDescriptor;
import hudson.tasks.BuildStepMonitor;
import hudson.tasks.Notifier;
import hudson.tasks.Publisher;
import edu.umd.cs.findbugs.annotations.NonNull;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import jenkins.tasks.SimpleBuildStep;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Freestyle/Post-build action: import JUnit XML into a JTM run.
 */
public final class JtmImportJUnitRecorder extends Notifier implements SimpleBuildStep, Serializable {

    private static final long serialVersionUID = 1L;

    private final String junitFile;
    private final String runId;
    private final String runName;
    private String projectScope;
    private final boolean createMissingTestCases;

    @DataBoundConstructor
    public JtmImportJUnitRecorder(String junitFile, String runId, String runName,
                                  String projectScope, boolean createMissingTestCases) {
        this.junitFile = StringUtils.defaultString(junitFile).trim();
        this.runId = StringUtils.defaultString(runId).trim();
        this.runName = StringUtils.defaultString(runName).trim();
        this.projectScope = StringUtils.defaultString(projectScope).trim();
        this.createMissingTestCases = createMissingTestCases;
    }

    /**
     * Legacy {@code &lt;projectKey&gt;} from job {@code config.xml}; merged when {@code projectScope} is blank.
     */
    @Deprecated
    @DataBoundSetter
    public void setProjectKey(String legacy) {
        if (StringUtils.isBlank(projectScope) && StringUtils.isNotBlank(legacy)) {
            projectScope = legacy.trim();
        }
    }

    public String getJunitFile() { return junitFile; }
    public String getRunId() { return runId; }
    public String getRunName() { return runName; }
    public String getProjectScope() { return projectScope; }
    public boolean isCreateMissingTestCases() { return createMissingTestCases; }

    @Override
    @SuppressWarnings("deprecation")
    public boolean perform(@NonNull AbstractBuild<?, ?> build, @NonNull Launcher launcher, @NonNull BuildListener listener) {
        return performOnRun(build, build.getWorkspace(), listener);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void perform(@NonNull Run<?, ?> run, @NonNull FilePath workspace, @NonNull Launcher launcher, @NonNull TaskListener listener) {
        performOnRun(run, workspace, listener);
    }

    private boolean performOnRun(Run<?, ?> build, FilePath workspace, TaskListener listener) {
        String logPrefix = "[JTM] importJUnit";
        String resolvedJunitFile = resolveBuildVariables(build, listener, junitFile);
        String resolvedRunId = resolveBuildVariables(build, listener, runId);
        String resolvedRunName = resolveBuildVariables(build, listener, runName);
        String resolvedProjectScope = resolveBuildVariables(build, listener, projectScope);

        if (StringUtils.isBlank(resolvedJunitFile)) {
            listener.error(logPrefix + " junitFile is required");
            build.setResult(Result.UNSTABLE);
            return true;
        }
        if (workspace == null) {
            listener.error(logPrefix + " workspace unavailable");
            build.setResult(Result.UNSTABLE);
            return true;
        }

        List<FilePath> xmlFiles;
        try {
            xmlFiles = resolveJUnitFiles(workspace, resolvedJunitFile);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            listener.error(logPrefix + " Could not access JUnit file: " + e.getMessage());
            build.setResult(Result.UNSTABLE);
            return true;
        }
        if (xmlFiles.isEmpty()) {
            listener.error(logPrefix + " JUnit file not found: " + resolvedJunitFile);
            build.setResult(Result.UNSTABLE);
            return true;
        }

        // Every matching file is imported into the same run; attachment paths stay relative to their own file.
        List<JUnitXmlImportParser.ImportedCase> allCases = new ArrayList<>();
        Map<JUnitXmlImportParser.ImportedCase, FilePath> xmlDirByCase = new IdentityHashMap<>();
        String suiteProjectScope = "";
        for (FilePath xml : xmlFiles) {
            JUnitXmlImportParser.ParseResult fileResult;
            try (InputStream in = xml.read()) {
                fileResult = JUnitXmlImportParser.parse(in);
            } catch (Exception e) {
                listener.error(logPrefix + " Could not parse JUnit XML " + xml.getName() + ": " + e.getMessage());
                build.setResult(Result.UNSTABLE);
                continue;
            }
            for (JUnitXmlImportParser.ImportedCase c : fileResult.getCases()) {
                allCases.add(c);
                xmlDirByCase.put(c, xml.getParent());
            }
            if (StringUtils.isBlank(suiteProjectScope)) {
                suiteProjectScope = StringUtils.trimToEmpty(fileResult.getProjectScope());
            }
        }
        JUnitXmlImportParser.ParseResult parsed = new JUnitXmlImportParser.ParseResult(allCases, suiteProjectScope);

        if (parsed.getResults().isEmpty()) {
            listener.getLogger().println(logPrefix + " No testcase entries found in " + resolvedJunitFile);
            return true;
        }
        TestCaseService testCaseService = TestCaseService.get();
        Map<String, String> existingByTitleAndProject = buildExistingByTitleAndProject(testCaseService);
        Set<String> qualifiedNamesByProject = buildQualifiedNamesByProject(testCaseService);
        // classname.name once a name was qualified in the project, whatever classes this import holds.
        parsed.qualifyTitlesSharedByClasses(
            c -> effectiveProjectScope(resolvedProjectScope, c.getProjectScope()),
            c -> {
                String project = effectiveProjectScope(resolvedProjectScope, c.getProjectScope());
                return existingByTitleAndProject.containsKey(
                        compositeTitleKey(c.getClassname() + "." + c.getDisplayTitle(), project))
                    || qualifiedNamesByProject.contains(compositeTitleKey(c.getDisplayTitle(), project));
            });

        int createdCases = 0;
        // When JUnit doesn't provide a JTM id (no "TC-..." in testcase name), we generate
        // continuous ids (TC-0001, TC-0002, ...) instead of deriving the id from the name.
        // Also, titles come from the junit testcase "name" directly (no "Auto from JUnit: " prefix).
        Map<String, String> sequentialIdsByCaseIdentifier = new java.util.LinkedHashMap<>();
        for (JUnitXmlImportParser.ImportedCase c : parsed.getCases()) {
            if (c.isExplicitIdProvided()) {
                continue;
            }
            String titleComposite = compositeTitleKey(
                c.getDisplayTitle(), effectiveProjectScope(resolvedProjectScope, c.getProjectScope()));
            String existingId = existingByTitleAndProject.get(titleComposite);
            if (StringUtils.isNotBlank(existingId)) {
                c.getResult().setTestCaseId(existingId);
                continue;
            }
            if (!createMissingTestCases) {
                // Keep the parser's stable AUTO-… id: allocating a TC id for a case that is never
                // created would leave results pointing at an id a later test case may receive.
                continue;
            }
            String newId = sequentialIdsByCaseIdentifier.computeIfAbsent(
                c.getCaseIdentifier(), k -> JtmStore.get().generateTestCaseId()
            );
            c.getResult().setTestCaseId(newId);
        }
        // One result per test case: a later PASSED must not hide a FAILED with the same id,
        // nor its attachments be replaced by the next case's.
        parsed.mergeCasesWithSameTestCaseId();

        for (JUnitXmlImportParser.ImportedCase c : parsed.getCases()) {
            TestCaseResult r = c.getResult();
            String caseProjectScope = effectiveProjectScope(resolvedProjectScope, c.getProjectScope());
            Optional<TestCase> existing = testCaseService.findById(r.getTestCaseId());
            if (existing.isEmpty() && createMissingTestCases) {
                try {
                    boolean createdNow = testCaseService.createTestCaseWithFixedIdIfAbsent(
                        r.getTestCaseId(),
                        c.getDisplayTitle(),
                        TestCase.TestCaseType.AUTOMATED,
                        TestCase.Priority.MEDIUM,
                        "postbuild",
                        caseProjectScope
                    );
                    existingByTitleAndProject.put(compositeTitleKey(c.getDisplayTitle(), caseProjectScope), r.getTestCaseId());
                    if (createdNow) {
                        createdCases++;
                    }
                } catch (Exception e) {
                    listener.getLogger().println(
                        logPrefix + " Could not auto-create testcase " + r.getTestCaseId() + ": " + e.getMessage());
                }
            }
        }

        // Resolve the target run only after ids were remapped, so linkedTestCaseIds match the results.
        TestRun targetRun;
        try {
            targetRun = resolveRun(build, parsed, resolvedRunId, resolvedRunName, resolvedProjectScope, resolvedJunitFile);
        } catch (Exception e) {
            listener.error(logPrefix + " Could not resolve target run: " + e.getMessage());
            build.setResult(Result.UNSTABLE);
            return true;
        }

        TestRunService runService = TestRunService.get();
        if (!parsed.getLinkedCaseIds().isEmpty()) {
            runService.appendLinkedTestCases(targetRun.getId(), new ArrayList<>(parsed.getLinkedCaseIds()), "postbuild");
        }
        WorkspaceAttachments copier = new WorkspaceAttachments(workspace, listener.getLogger(), logPrefix);
        int attached = 0;
        for (JUnitXmlImportParser.ImportedCase c : parsed.getCases()) {
            TestCaseResult r = c.getResult();
            if (!c.getAttachmentPaths().isEmpty() && StringUtils.isNotBlank(r.getTestCaseId())) {
                r.setAttachments(copier.copy(xmlDirByCase.get(c), targetRun.getId(), r.getTestCaseId(),
                    c.getAttachmentPaths()));
                attached += r.getAttachments().size();
            }
            runService.addResult(targetRun.getId(), r, true);
        }

        listener.getLogger().println(logPrefix + " Imported " + parsed.getResults().size()
            + " results from " + xmlFiles.size() + " file(s) into run " + targetRun.getId() + " (created cases: " + createdCases
            + (attached > 0 ? ", attachments: " + attached : "") + ")");
        return true;
    }

    private String resolveBuildVariables(Run<?, ?> build, TaskListener listener, String value) {
        if (StringUtils.isBlank(value)) {
            return value;
        }
        try {
            EnvVars env = build.getEnvironment(listener);
            return env.expand(value);
        } catch (Exception e) {
            return value;
        }
    }

    /** All files matching a pattern with {@code *} / {@code ?} (sorted by path), else the one named file if it exists. */
    private List<FilePath> resolveJUnitFiles(FilePath workspace, String resolvedJunitFile)
        throws IOException, InterruptedException {
        if (resolvedJunitFile.contains("*") || resolvedJunitFile.contains("?")) {
            List<FilePath> matches = new ArrayList<>(Arrays.asList(workspace.list(resolvedJunitFile)));
            matches.sort(Comparator.comparing(FilePath::getRemote));
            return matches;
        }
        FilePath file = workspace.child(resolvedJunitFile);
        return file.exists() ? List.of(file) : List.of();
    }

    private Map<String, String> buildExistingByTitleAndProject(TestCaseService testCaseService) {
        Map<String, String> byTitleProject = new HashMap<>();
        for (TestCase tc : testCaseService.findAll()) {
            byTitleProject.putIfAbsent(compositeTitleKey(tc.getTitle(), tc.getProjectScope()), tc.getId());
        }
        return byTitleProject;
    }

    /**
     * Title keys of the names that existing test cases carry qualified as {@code classname.name}:
     * for {@code shop.CartIT.addsItem} the keys of {@code CartIT.addsItem} and {@code addsItem}
     * (a classname has no spaces; the name may contain dots).
     */
    private Set<String> buildQualifiedNamesByProject(TestCaseService testCaseService) {
        Set<String> names = new HashSet<>();
        for (TestCase tc : testCaseService.findAll()) {
            String title = StringUtils.trimToEmpty(tc.getTitle());
            for (int dot = title.indexOf('.'); dot > 0 && dot < title.length() - 1; dot = title.indexOf('.', dot + 1)) {
                if (StringUtils.containsWhitespace(title.substring(0, dot))) {
                    break;
                }
                names.add(compositeTitleKey(title.substring(dot + 1), tc.getProjectScope()));
            }
        }
        return names;
    }

    private String compositeTitleKey(String title, String projectScope) {
        String normalizedTitle = StringUtils.trimToEmpty(title).toLowerCase(Locale.ROOT);
        String normalizedProject = StringUtils.trimToEmpty(projectScope).toLowerCase(Locale.ROOT);
        return normalizedProject + "::" + normalizedTitle;
    }

    /**
     * The configured project scope wins; {@code <testsuite name="...">} is only a fallback when it is blank.
     */
    private static String effectiveProjectScope(String configuredProjectScope, String testsuiteProjectScope) {
        if (StringUtils.isNotBlank(configuredProjectScope)) {
            return configuredProjectScope.trim();
        }
        return StringUtils.trimToEmpty(testsuiteProjectScope);
    }

    private TestRun resolveRun(Run<?, ?> build, JUnitXmlImportParser.ParseResult parsed,
                               String resolvedRunId, String resolvedRunName,
                               String resolvedProjectScope, String resolvedJunitFile) {
        if (StringUtils.isNotBlank(resolvedRunId)) {
            return TestRunService.get().getByIdOrThrow(resolvedRunId);
        }
        String jobName = build.getParent().getFullName();
        int buildNum = build.getNumber();
        String branch = "";
        String notes = "Imported from JUnit file: " + resolvedJunitFile;
        String display = StringUtils.isNotBlank(resolvedRunName) ? resolvedRunName : ("JUnit Import — " + jobName + " #" + buildNum);
        String projectScopeForRun = effectiveProjectScope(resolvedProjectScope, parsed.getProjectScope());
        TestRun run = TestRunService.get().createAdHocRun(
            display, jobName, buildNum, branch, notes,
            new ArrayList<>(parsed.getLinkedCaseIds()), "postbuild", projectScopeForRun
        );
        run.setStartedAt(Instant.now());
        JtmStore.get().saveRun(run);
        return run;
    }

    @Override
    public BuildStepMonitor getRequiredMonitorService() {
        return BuildStepMonitor.NONE;
    }

    @Extension
    public static final class DescriptorImpl extends BuildStepDescriptor<Publisher> {
        @Override
        public boolean isApplicable(Class<? extends AbstractProject> jobType) {
            return true;
        }

        @NonNull
        @Override
        public String getDisplayName() {
            return "JTM: Import JUnit results into test run";
        }
    }

}
