package io.jenkins.plugins.jtm;

import hudson.ExtensionList;
import hudson.XmlFile;
import hudson.model.Saveable;
import hudson.model.User;
import hudson.model.listeners.SaveableListener;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.jtm.security.JtmPermissions;
import io.jenkins.plugins.jtm.ui.actions.JtmProjectFilter;
import io.jenkins.plugins.jtm.ui.actions.JtmUserPreferredProjectProperty;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link JtmProjectFilter}: {@code ?project=}, {@code ?jtmAllProjects=1} and fallback to the
 * signed-in user's saved preference.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmProjectFilterTest {

    private static final String USER = "alice";

    @BeforeEach
    public void setUp(JenkinsRule j) {
        // MockAuthorizationStrategy expands implied permissions when the grant is built,
        // so the JTM permissions must be registered (class loaded) first.
        assertThat(JtmPermissions.TEST_VIEW).isNotNull();
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
            .grant(Jenkins.ADMINISTER).everywhere().to(USER));
    }

    @Test
    public void projectParam_isSavedAsPreference(JenkinsRule j) throws Exception {
        try (JenkinsRule.WebClient wc = login(j)) {
            wc.goTo("jtm/testcases/?project=%20Demo%20");
            assertThat(preference()).isEqualTo("Demo");

            // no parameter: the saved preference stays in effect
            wc.goTo("jtm/testcases/");
            assertThat(preference()).isEqualTo("Demo");
        }
    }

    @Test
    public void unchangedProjectParam_doesNotRewriteUserConfig(JenkinsRule j) throws Exception {
        AtomicInteger userSaves = new AtomicInteger();
        SaveableListener listener = new SaveableListener() {
            @Override
            public void onChange(Saveable o, XmlFile file) {
                if (o instanceof User && USER.equals(((User) o).getId())) {
                    userSaves.incrementAndGet();
                }
            }
        };
        try (JenkinsRule.WebClient wc = login(j)) {
            ExtensionList.lookup(SaveableListener.class).add(listener);
            try {
                wc.goTo("jtm/testcases/?project=Demo");
                assertThat(preference()).isEqualTo("Demo");
                assertThat(userSaves.get()).isLessThanOrEqualTo(1);

                userSaves.set(0);
                wc.goTo("jtm/testcases/?project=Demo");
                wc.goTo("jtm/runs/?project=Demo");
                assertThat(userSaves.get()).isZero();

                wc.goTo("jtm/testcases/?project=Other");
                assertThat(preference()).isEqualTo("Other");
                assertThat(userSaves.get()).isEqualTo(1);
            } finally {
                ExtensionList.lookup(SaveableListener.class).remove(listener);
            }
        }
    }

    @Test
    public void emptyProjectParam_clearsPreference(JenkinsRule j) throws Exception {
        savePreference("Demo");
        try (JenkinsRule.WebClient wc = login(j)) {
            wc.goTo("jtm/testcases/?project=");
        }
        assertThat(preference()).isNull();
    }

    @Test
    public void allProjectsFlag_clearsPreference(JenkinsRule j) throws Exception {
        savePreference("Demo");
        try (JenkinsRule.WebClient wc = login(j)) {
            wc.goTo("jtm/testcases/?jtmAllProjects=1&project=Other");
        }
        assertThat(preference()).isNull();
    }

    @Test
    public void withoutRequest_fallsBackToUserPreference() throws Exception {
        savePreference("My Project");
        try (ACLContext ignored = ACL.as2(User.getById(USER, true).impersonate2())) {
            assertThat(JtmProjectFilter.current()).isEqualTo("My Project");
            assertThat(JtmProjectFilter.urlQueryParam()).isEqualTo("?project=My+Project");

            JtmProjectFilter.clearPreferredProjectForCurrentUser();
            assertThat(JtmProjectFilter.current()).isNull();
            assertThat(JtmProjectFilter.urlQueryParam()).isEmpty();
        }
        assertThat(preference()).isNull();
    }

    @Test
    public void withoutUser_isAllProjects() {
        try (ACLContext ignored = ACL.as2(Jenkins.ANONYMOUS2)) {
            assertThat(JtmProjectFilter.current()).isNull();
            assertThat(JtmProjectFilter.urlQueryParam()).isEmpty();
            // must not throw without a user
            JtmProjectFilter.clearPreferredProjectForCurrentUser();
        }
    }

    @Test
    public void userProperty_trimsAndMergesLegacyKey() {
        JtmUserPreferredProjectProperty p = new JtmUserPreferredProjectProperty("  ");
        assertThat(p.getPreferredProjectScope()).isNull();
        p.setPreferredProjectKey(" Legacy ");
        assertThat(p.getPreferredProjectScope()).isEqualTo("Legacy");
        p.setPreferredProjectKey("Ignored");
        assertThat(p.getPreferredProjectScope()).isEqualTo("Legacy");
        p.setPreferredProjectScope(" New ");
        assertThat(p.getPreferredProjectScope()).isEqualTo("New");
    }

    private static JenkinsRule.WebClient login(JenkinsRule j) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        wc.login(USER);
        return wc;
    }

    private static void savePreference(String scope) throws Exception {
        User u = User.getById(USER, true);
        u.addProperty(new JtmUserPreferredProjectProperty(scope));
        u.save();
    }

    private static String preference() {
        JtmUserPreferredProjectProperty p =
            User.getById(USER, true).getProperty(JtmUserPreferredProjectProperty.class);
        return p == null ? null : p.getPreferredProjectScope();
    }
}
