package io.jenkins.plugins.jtm;

import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestSuiteService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import io.jenkins.plugins.jtm.security.JtmPermissions;
import jenkins.model.Jenkins;
import org.htmlunit.FormEncodingType;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.springframework.security.access.AccessDeniedException;

import java.net.URL;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks that users without JTM permissions are refused by services and HTTP endpoints.
 * CSRF crumbs are disabled so a 403 can only come from the permission check; every denied
 * request has a positive control with a permitted user.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmPermissionsTest {

    /** Authenticated, but no permissions at all. */
    private static final String NOBODY = "nobody";
    /** Only Overall/Read, like anonymous users on instances with anonymous read access. */
    private static final String READER = "reader";
    private static final String EDITOR = "editor";
    private static final String EXECUTOR = "executor";
    private static final String JTM_ADMIN = "jtmadmin";

    private TestCase existing;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        existing = TestCaseService.get().createTestCase(
            "Permission target", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "setup");

        j.jenkins.setCrumbIssuer(null);
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        // JtmPermissions is already loaded (createTestCase checks it), which matters because
        // MockAuthorizationStrategy expands implied permissions when a grant is built.
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
            .grant(Jenkins.READ).everywhere().to(READER)
            .grant(Jenkins.READ, JtmPermissions.TEST_EDIT).everywhere().to(EDITOR)
            .grant(Jenkins.READ, JtmPermissions.TEST_EXECUTE).everywhere().to(EXECUTOR)
            .grant(Jenkins.READ, JtmPermissions.TEST_ADMIN).everywhere().to(JTM_ADMIN));
    }

    // ── Permission checks ─────────────────────────────────────────────────────

    @Test
    public void userWithoutPermissions_hasNoJtmPermission() {
        try (ACLContext ignored = as(NOBODY)) {
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_VIEW)).isFalse();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EXECUTE)).isFalse();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EDIT)).isFalse();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_ADMIN)).isFalse();
            assertThat(JtmPermissions.canEditTestCase(existing)).isFalse();
            assertThat(JtmPermissions.canDeleteTestCase(existing)).isFalse();
            assertThatThrownBy(() -> JtmPermissions.checkEditTestCase(existing))
                .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> JtmPermissions.checkDeleteTestCase(existing))
                .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    public void editor_hasViewExecuteAndEdit() {
        try (ACLContext ignored = as(EDITOR)) {
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_VIEW)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EXECUTE)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EDIT)).isTrue();
            assertThat(JtmPermissions.canEditTestCase(existing)).isTrue();
            JtmPermissions.checkDeleteTestCase(existing);
        }
    }

    @Test
    public void editor_hasNoAdmin() {
        try (ACLContext ignored = as(EDITOR)) {
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_ADMIN)).isFalse();
            assertThatThrownBy(() -> JtmPermissions.checkPermission(JtmPermissions.TEST_ADMIN))
                .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    public void overallRead_grantsNoJtmPermission() {
        try (ACLContext ignored = as(READER)) {
            assertThat(JtmPermissions.hasPermission(Jenkins.READ)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_VIEW)).isFalse();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EXECUTE)).isFalse();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EDIT)).isFalse();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_ADMIN)).isFalse();
        }
    }

    @Test
    public void jtmAdmin_hasAllJtmPermissionsButNotAdminister() {
        try (ACLContext ignored = as(JTM_ADMIN)) {
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_VIEW)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EXECUTE)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EDIT)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_ADMIN)).isTrue();
            assertThat(JtmPermissions.hasPermission(Jenkins.ADMINISTER)).isFalse();
        }
    }

    @Test
    public void jenkinsAdministrator_hasAllJtmPermissions() {
        try (ACLContext ignored = ACL.as2(ACL.SYSTEM2)) {
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_VIEW)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EXECUTE)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_EDIT)).isTrue();
            assertThat(JtmPermissions.hasPermission(JtmPermissions.TEST_ADMIN)).isTrue();
        }
    }

    // ── Services ──────────────────────────────────────────────────────────────

    @Test
    public void testCaseService_refusesUserWithoutPermissions() {
        TestCaseService service = TestCaseService.get();
        try (ACLContext ignored = as(NOBODY)) {
            assertThatThrownBy(() -> service.findById(existing.getId()))
                .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> service.createTestCase(
                "Denied", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, NOBODY))
                .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> service.updateStatus(
                existing.getId(), TestCase.TestCaseStatus.PASSED, NOBODY, 1, 0))
                .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> service.deleteTestCase(existing.getId(), NOBODY))
                .isInstanceOf(AccessDeniedException.class);
        }
        assertThat(exists(existing.getId())).isTrue();
        assertThat(caseStatus()).isEqualTo(TestCase.TestCaseStatus.PENDING);

        try (ACLContext ignored = as(EDITOR)) {
            service.updateStatus(existing.getId(), TestCase.TestCaseStatus.PASSED, EDITOR, 1, 0);
        }
        assertThat(caseStatus()).isEqualTo(TestCase.TestCaseStatus.PASSED);
    }

    @Test
    public void testSuiteService_refusesUserWithoutPermissions() {
        try (ACLContext ignored = as(NOBODY)) {
            assertThatThrownBy(() -> TestSuiteService.get().createSuite("Denied", null, NOBODY))
                .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> TestSuiteService.get().findAll())
                .isInstanceOf(AccessDeniedException.class);
        }
        try (ACLContext ignored = as(JTM_ADMIN)) {
            String id = TestSuiteService.get().createSuite("Allowed", null, JTM_ADMIN).getId();
            TestSuiteService.get().deleteSuite(id, JTM_ADMIN);
        }
    }

    // ── HTTP endpoints ────────────────────────────────────────────────────────

    @Test
    public void listPage_deniedWithoutViewPermission(JenkinsRule j) throws Exception {
        assertThat(get(j, NOBODY, "jtm/testcases/")).isEqualTo(403);
        assertThat(get(j, EDITOR, "jtm/testcases/")).isEqualTo(200);
    }

    @Test
    public void createForm_deniedWithoutEditPermission(JenkinsRule j) throws Exception {
        assertThat(get(j, NOBODY, "jtm/testcases/newcase")).isEqualTo(403);
        assertThat(get(j, EDITOR, "jtm/testcases/newcase")).isEqualTo(200);
    }

    @Test
    public void newRunForm_requiresSamePermissionAsSavingRun(JenkinsRule j) throws Exception {
        assertThat(get(j, NOBODY, "jtm/runs/newrun")).isEqualTo(403);
        assertThat(post(j, NOBODY, "jtm/saverun",
            List.of(new NameValuePair("name", "Denied run")))).isEqualTo(403);

        assertThat(get(j, EXECUTOR, "jtm/runs/newrun")).isEqualTo(200);
        assertThat(post(j, EXECUTOR, "jtm/saverun",
            List.of(new NameValuePair("name", "Executor run")))).isEqualTo(200);
        assertThat(JtmStore.get().findRecentRuns(100))
            .anyMatch(r -> "Executor run".equals(r.getName()));
    }

    @Test
    public void deleteTestCase_deniedWithoutPermission_allowedForEditor(JenkinsRule j) throws Exception {
        List<NameValuePair> params = List.of(new NameValuePair("jtmCaseId", existing.getId()));

        assertThat(post(j, NOBODY, "jtm/deletetestcase", params)).isEqualTo(403);
        assertThat(exists(existing.getId())).isTrue();

        assertThat(post(j, EDITOR, "jtm/deletetestcase", params)).isEqualTo(200);
        assertThat(exists(existing.getId())).isFalse();
    }

    @Test
    public void detailDelete_deniedWithoutPermission(JenkinsRule j) throws Exception {
        assertThat(post(j, NOBODY, "jtm/testcases/" + existing.getId() + "/delete", List.of()))
            .isEqualTo(403);
        assertThat(exists(existing.getId())).isTrue();
    }

    @Test
    public void editTestCase_deniedWithoutPermission_allowedForEditor(JenkinsRule j) throws Exception {
        List<NameValuePair> params = List.of(
            new NameValuePair("jtmCaseId", existing.getId()),
            new NameValuePair("title", "Changed"));

        assertThat(post(j, NOBODY, "jtm/edittestcase", params)).isEqualTo(403);
        assertThat(caseTitle()).isEqualTo("Permission target");

        assertThat(post(j, EDITOR, "jtm/edittestcase", params)).isEqualTo(200);
        assertThat(caseTitle()).isEqualTo("Changed");
    }

    @Test
    public void importCases_deniedWithoutPermission_allowedForEditor(JenkinsRule j) throws Exception {
        String id = "TC-PERM-IMPORT-" + System.nanoTime();
        List<NameValuePair> params = List.of(new NameValuePair("importJson",
            "{\"version\":1,\"testCases\":[{\"id\":\"" + id + "\",\"title\":\"Imported\"}]}"));

        assertThat(post(j, NOBODY, "jtm/importcases", params)).isEqualTo(403);
        assertThat(exists(id)).isFalse();

        assertThat(post(j, EDITOR, "jtm/importcases", params)).isEqualTo(200);
        assertThat(exists(id)).isTrue();
    }

    @Test
    public void apiCreateTestCase_deniedWithoutPermission(JenkinsRule j) throws Exception {
        assertThat(post(j, NOBODY, "jtm/api/testcases/create",
            List.of(new NameValuePair("title", "Via API")))).isEqualTo(403);
    }

    @Test
    public void exportBranding_deniedWithoutPermission_allowedForJtmAdmin(JenkinsRule j) throws Exception {
        assertThat(get(j, NOBODY, "jtm/exportBranding")).isEqualTo(403);
        assertThat(post(j, NOBODY, "jtm/exportBrandingClear", List.of())).isEqualTo(403);
        assertThat(get(j, JTM_ADMIN, "jtm/exportBranding")).isEqualTo(200);
    }

    @Test
    public void exportBranding_deniedForEditor(JenkinsRule j) throws Exception {
        assertThat(get(j, EDITOR, "jtm/exportBranding")).isEqualTo(403);
        assertThat(post(j, EDITOR, "jtm/exportBrandingClear", List.of())).isEqualTo(403);
    }

    @Test
    public void overallRead_cannotViewOrDelete(JenkinsRule j) throws Exception {
        assertThat(get(j, READER, "jtm/testcases/")).isEqualTo(403);
        assertThat(post(j, READER, "jtm/deletetestcase",
            List.of(new NameValuePair("jtmCaseId", existing.getId())))).isEqualTo(403);
        assertThat(exists(existing.getId())).isTrue();
    }

    @Test
    public void resetData_requiresJenkinsAdministerNotJtmAdmin(JenkinsRule j) throws Exception {
        assertThat(post(j, JTM_ADMIN, "jtm/resetJtmData", List.of())).isEqualTo(403);
        assertThat(exists(existing.getId())).isTrue();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static ACLContext as(String user) {
        return ACL.as2(User.getById(user, true).impersonate2());
    }

    private static boolean exists(String id) {
        return JtmStore.get().findTestCaseById(id).isPresent();
    }

    private String caseTitle() {
        return JtmStore.get().findTestCaseById(existing.getId()).orElseThrow().getTitle();
    }

    private TestCase.TestCaseStatus caseStatus() {
        return JtmStore.get().findTestCaseById(existing.getId()).orElseThrow().getLastStatus();
    }

    private static JenkinsRule.WebClient client(JenkinsRule j, String user) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        wc.getOptions().setJavaScriptEnabled(false);
        wc.login(user);
        return wc;
    }

    private static int get(JenkinsRule j, String user, String path) throws Exception {
        try (JenkinsRule.WebClient wc = client(j, user)) {
            return wc.getPage(new URL(j.getURL() + path)).getWebResponse().getStatusCode();
        }
    }

    private static int post(JenkinsRule j, String user, String path, List<NameValuePair> params)
        throws Exception {
        try (JenkinsRule.WebClient wc = client(j, user)) {
            WebRequest req = new WebRequest(new URL(j.getURL() + path), HttpMethod.POST);
            req.setEncodingType(FormEncodingType.URL_ENCODED);
            req.setRequestParameters(params);
            return wc.getPage(req).getWebResponse().getStatusCode();
        }
    }
}
