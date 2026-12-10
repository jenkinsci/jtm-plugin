package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.security.JtmPermissions;
import jenkins.model.Jenkins;
import org.htmlunit.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;

import java.net.URL;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Edit, delete and branding controls are only rendered for users who may use them;
 * otherwise they would only lead to a 403.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmPermissionGatedControlsTest {

    private static final String VIEWER = "viewer";
    private static final String EDITOR = "editor";
    private static final String JTM_ADMIN = "jtmadmin";

    private TestCase tc;
    private TestRun run;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        tc = TestCaseService.get().createTestCase(
            "Gated", TestCase.TestCaseType.MANUAL, TestCase.Priority.LOW, "setup");
        run = TestRunService.get().createAdHocRun("Gated run", "gated-job", 1, "", null,
            List.of(tc.getId()), "setup", "");

        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
            .grant(Jenkins.READ, JtmPermissions.TEST_VIEW).everywhere().to(VIEWER)
            .grant(Jenkins.READ, JtmPermissions.TEST_EDIT).everywhere().to(EDITOR)
            .grant(Jenkins.READ, JtmPermissions.TEST_ADMIN).everywhere().to(JTM_ADMIN));
    }

    @Test
    public void viewer_seesNoEditOrDeleteControlsForTestCases(JenkinsRule j) throws Exception {
        String detail = render(j, VIEWER, "jtm/testcases/" + tc.getId() + "/");
        assertThat(detail).doesNotContain("/jtm/testcases/" + tc.getId() + "/edit");
        assertThat(detail).doesNotContain("/jtm/testcases/" + tc.getId() + "/delete");

        String list = render(j, VIEWER, "jtm/testcases/");
        assertThat(list).doesNotContain("/jtm/testcases/" + tc.getId() + "/edit");
        assertThat(list).doesNotContain("jtm-tc-delete-selected");
    }

    @Test
    public void editor_seesEditAndDeleteControlsForTestCases(JenkinsRule j) throws Exception {
        String detail = render(j, EDITOR, "jtm/testcases/" + tc.getId() + "/");
        assertThat(detail).contains("/jtm/testcases/" + tc.getId() + "/edit");
        assertThat(detail).contains("/jtm/testcases/" + tc.getId() + "/delete");

        String list = render(j, EDITOR, "jtm/testcases/");
        assertThat(list).contains("/jtm/testcases/" + tc.getId() + "/edit");
        assertThat(list).contains("jtm-tc-delete-selected");
    }

    @Test
    public void runDetail_deleteUnlinkAndBrandingFollowPermissions(JenkinsRule j) throws Exception {
        String path = "jtm/runs/" + run.getId() + "/";

        String viewer = render(j, VIEWER, path);
        assertThat(viewer).doesNotContain("/deleteRun").doesNotContain("/removeLinked")
            .doesNotContain("/jtm/exportBranding");

        String editor = render(j, EDITOR, path);
        assertThat(editor).contains("/deleteRun").contains("/removeLinked")
            .doesNotContain("/jtm/exportBranding");

        String admin = render(j, JTM_ADMIN, path);
        assertThat(admin).contains("/deleteRun").contains("/jtm/exportBranding");
    }

    private static String render(JenkinsRule j, String user, String path) throws Exception {
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            wc.getOptions().setJavaScriptEnabled(false);
            wc.login(user);
            Page page = wc.getPage(new URL(j.getURL() + path));
            assertThat(page.getWebResponse().getStatusCode()).isEqualTo(200);
            return page.getWebResponse().getContentAsString();
        }
    }
}
