package io.jenkins.plugins.jtm.ui.actions;

import hudson.model.Action;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestStep;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import io.jenkins.plugins.jtm.security.JtmPermissions;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.verb.GET;
import org.kohsuke.stapler.verb.POST;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Detail view for a single test case — must be {@code public} so Stapler/Jelly resolve views
 * ({@code TestCaseDetailAction/index.jelly}, {@code edit.jelly}) reliably on all Jenkins versions.
 */
public final class TestCaseDetailAction implements Action {

    private final TestCase testCase;

    public TestCaseDetailAction(TestCase tc) {
        this.testCase = tc;
    }

    @Override
    public String getIconFileName() {
        return null;
    }

    @Override
    public String getDisplayName() {
        return testCase.getTitle();
    }

    @Override
    public String getUrlName() {
        return testCase.getId();
    }

    /** Job URL relative to the Jenkins root, or null when the job does not exist (see {@link JobLinks}). */
    public String getJobUrl(String jobName) {
        return JobLinks.url(jobName);
    }

    public TestCase getTestCase() {
        return testCase;
    }

    public int getMaxTitleLength() {
        return TestCaseService.MAX_TITLE_LENGTH;
    }

    public boolean canEdit() {
        return JtmPermissions.canEditTestCase(testCase);
    }

    public boolean canExecute() {
        return JtmPermissions.hasPermission(JtmPermissions.TEST_EXECUTE);
    }

    public boolean canAdmin() {
        return JtmPermissions.hasPermission(JtmPermissions.TEST_ADMIN);
    }

    public boolean canDelete() {
        return JtmPermissions.canDeleteTestCase(testCase);
    }

    /**
     * GET …/testcases/{id}/edit — forward explicitly (nested Stapler dispatch is fragile).
     */
    @GET
    public HttpResponse doEdit(StaplerRequest2 req, StaplerResponse2 rsp) {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EDIT);
        JtmPermissions.checkEditTestCase(testCase);
        return HttpResponses.forwardToView(this, "editPage.jelly");
    }

    /**
     * POST …/testcases/{id}/delete — same object as GET detail (CSRF / routing work reliably).
     */
    @POST
    public void doDelete(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkDeleteTestCase(testCase);
        String user = currentUser();
        TestCaseService.get().deleteTestCase(testCase.getId(), user);
        rsp.sendRedirect2(req.getContextPath() + "/jtm/testcases/");
    }

    /** Short locale date/time of the last execution, or "—" if the case never ran. */
    public String getLastRunDisplay() {
        Instant lastRunAt = testCase.getLastRunAt();
        if (lastRunAt == null) {
            return "—";
        }
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
            .withLocale(Locale.getDefault())
            .withZone(ZoneId.systemDefault())
            .format(lastRunAt);
    }

    public boolean hasSteps() {
        return testCase.getSteps() != null && !testCase.getSteps().isEmpty();
    }

    /**
     * Row indices for edit.jelly: one row ({@code 0}) when there are no steps, else {@code 0..n-1}.
     */
    public List<Integer> getStepRowIndices() {
        List<TestStep> steps = testCase.getSteps();
        if (steps == null || steps.isEmpty()) {
            return Collections.singletonList(0);
        }
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            out.add(i);
        }
        return out;
    }

    public List<String> getProjectOptions() {
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        return JtmStore.get().findDistinctProjectScopes();
    }

    public String getSelectedProject() {
        return StringUtils.defaultString(JtmProjectFilter.current());
    }

    public String getProjectUrlQuery() {
        return JtmProjectFilter.urlQueryParam();
    }

    public String getProjectScopeSelection() {
        return StringUtils.defaultString(testCase.getProjectScope());
    }

    public List<String> getProjectScopeSelectOptions() {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EDIT);
        return JtmStore.get().findDistinctProjectScopesIncluding(getProjectScopeSelection());
    }

    public TestStep getStepAt(int index) {
        if (index < 0 || index >= testCase.getSteps().size()) {
            return null;
        }
        return testCase.getSteps().get(index);
    }

    public TestStep getStepAt(Integer index) {
        return index == null ? null : getStepAt(index.intValue());
    }

    public String getTagsCommaSeparated() {
        if (testCase.getTags() == null || testCase.getTags().isEmpty()) {
            return "";
        }
        return String.join(", ", testCase.getTags());
    }

    public boolean isSelectedType(String name) {
        return name != null && testCase.getType().name().equals(name);
    }

    public boolean isSelectedPriority(String name) {
        return name != null && testCase.getPriority().name().equals(name);
    }

    public boolean isSelectedRisk(String name) {
        return name != null && testCase.getRisk().name().equals(name);
    }

    public boolean isSelectedLifecycle(String name) {
        return name != null && testCase.getLifecycleStatus().name().equals(name);
    }

    public List<String> getTestCaseTypeOptions() {
        List<String> out = new ArrayList<>();
        for (TestCase.TestCaseType t : TestCase.TestCaseType.values()) {
            out.add(t.name());
        }
        return out;
    }

    public List<String> getPriorityOptions() {
        List<String> out = new ArrayList<>();
        for (TestCase.Priority p : TestCase.Priority.values()) {
            out.add(p.name());
        }
        return out;
    }

    public List<String> getRiskOptions() {
        List<String> out = new ArrayList<>();
        for (TestCase.Risk r : TestCase.Risk.values()) {
            out.add(r.name());
        }
        return out;
    }

    public List<String> getLifecycleOptions() {
        List<String> out = new ArrayList<>();
        for (TestCase.LifecycleStatus s : TestCase.LifecycleStatus.values()) {
            out.add(s.name());
        }
        return out;
    }

    @POST
    public void doUpdateStatus(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        JtmPermissions.checkPermission(JtmPermissions.TEST_EXECUTE);
        String statusStr = req.getParameter("status");
        hudson.model.User currentUser = hudson.model.User.current();
        String user = currentUser != null && currentUser.getId() != null
            ? currentUser.getId() : "anonymous";
        try {
            TestCase.TestCaseStatus s = TestCase.TestCaseStatus.valueOf(statusStr.toUpperCase(Locale.ROOT));
            TestCaseService.get().updateStatus(testCase.getId(), s, user, 0, 3);
        } catch (IllegalArgumentException ignored) {
            // ignore invalid status
        }
        rsp.sendRedirect2(req.getContextPath() + "/jtm/testcases/" + testCase.getId() + "/");
    }

    private static String currentUser() {
        hudson.model.User u = hudson.model.User.current();
        return u != null ? u.getId() : "anonymous";
    }
}
