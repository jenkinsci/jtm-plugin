package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestSuite;
import io.jenkins.plugins.jtm.core.service.TestSuiteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(JtmJenkinsExtension.class)
public class TestSuiteServiceTest {

    private TestSuiteService service;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        service = TestSuiteService.get();
    }

    @Test
    public void createSuite_trimsNameAndRegistersRoot() {
        TestSuite root = service.createSuite("  Root  ", null, "qa");
        assertThat(root.getName()).isEqualTo("Root");
        assertThat(root.getCreatedBy()).isEqualTo("qa");
        assertThat(root.isRoot()).isTrue();
        assertThat(service.findById(root.getId())).isPresent();
        assertThat(service.findRoots()).extracting(TestSuite::getId).contains(root.getId());
        assertThat(service.findAll()).extracting(TestSuite::getId).contains(root.getId());
    }

    @Test
    public void createSuite_blankName_throws() {
        assertThatThrownBy(() -> service.createSuite(" ", null, "qa"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void createChild_isLinkedToParent_andPathIsBuilt() {
        TestSuite root = service.createSuite("Root", null, "qa");
        TestSuite auth = service.createSuite("Auth", root.getId(), "qa");
        TestSuite twoFa = service.createSuite("2FA", auth.getId(), "qa");

        assertThat(service.findById(root.getId()).orElseThrow().getChildSuiteIds()).containsExactly(auth.getId());
        assertThat(service.findRoots()).extracting(TestSuite::getId).doesNotContain(auth.getId());
        assertThat(service.getSuitePath(twoFa.getId())).isEqualTo("Root > Auth > 2FA");
        assertThat(service.getSuitePath("SUITE-UNKNOWN")).isEmpty();
    }

    @Test
    public void getAllTestCaseIds_collectsRecursively() {
        TestSuite root = service.createSuite("Root", null, "qa");
        TestSuite child = service.createSuite("Child", root.getId(), "qa");
        service.assignTestCase(root.getId(), "TC-A", "qa");
        service.assignTestCase(root.getId(), "TC-A", "qa");
        service.assignTestCase(child.getId(), "TC-B", "qa");

        assertThat(service.getAllTestCaseIds(root.getId())).containsExactly("TC-A", "TC-B");
        assertThat(service.getAllTestCaseIds(child.getId())).containsExactly("TC-B");
        assertThat(service.getAllTestCaseIds("SUITE-UNKNOWN")).isEmpty();
    }

    @Test
    public void updateSuite_renames() {
        TestSuite s = service.createSuite("Old", null, "qa");
        service.updateSuite(s.getId(), " New ", "qa");
        assertThat(service.findById(s.getId()).orElseThrow().getName()).isEqualTo("New");
        assertThatThrownBy(() -> service.updateSuite(s.getId(), "", "qa"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void unknownSuite_throwsNoSuchElement() {
        assertThatThrownBy(() -> service.updateSuite("SUITE-UNKNOWN", "x", "qa"))
            .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.assignTestCase("SUITE-UNKNOWN", "TC-1", "qa"))
            .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.deleteSuite("SUITE-UNKNOWN", "qa"))
            .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    public void deleteSuite_removesItFromParent() {
        TestSuite root = service.createSuite("Root", null, "qa");
        TestSuite child = service.createSuite("Child", root.getId(), "qa");

        service.deleteSuite(child.getId(), "qa");

        assertThat(service.findById(child.getId())).isEmpty();
        assertThat(service.findById(root.getId()).orElseThrow().getChildSuiteIds()).isEmpty();
    }

    @Test
    public void deleteSuite_reattachesChildrenToParent() {
        TestSuite root = service.createSuite("Root", null, "qa");
        TestSuite first = service.createSuite("First", root.getId(), "qa");
        TestSuite middle = service.createSuite("Middle", root.getId(), "qa");
        TestSuite last = service.createSuite("Last", root.getId(), "qa");
        TestSuite childA = service.createSuite("A", middle.getId(), "qa");
        TestSuite childB = service.createSuite("B", middle.getId(), "qa");
        service.assignTestCase(childA.getId(), "TC-A", "qa");

        service.deleteSuite(middle.getId(), "qa");

        assertThat(service.findById(root.getId()).orElseThrow().getChildSuiteIds())
            .containsExactly(first.getId(), childA.getId(), childB.getId(), last.getId());
        assertThat(service.findById(childA.getId()).orElseThrow().getParentId()).isEqualTo(root.getId());
        assertThat(service.findById(childB.getId()).orElseThrow().getParentId()).isEqualTo(root.getId());
        assertThat(service.getSuitePath(childA.getId())).isEqualTo("Root > A");
        assertThat(service.getAllTestCaseIds(root.getId())).containsExactly("TC-A");
    }

    @Test
    public void deleteRootSuite_promotesChildrenToRoots() {
        TestSuite root = service.createSuite("Root", null, "qa");
        TestSuite child = service.createSuite("Child", root.getId(), "qa");
        TestSuite grandChild = service.createSuite("GrandChild", child.getId(), "qa");

        service.deleteSuite(root.getId(), "qa");

        TestSuite reloaded = service.findById(child.getId()).orElseThrow();
        assertThat(reloaded.isRoot()).isTrue();
        assertThat(reloaded.getChildSuiteIds()).containsExactly(grandChild.getId());
        assertThat(service.findRoots()).extracting(TestSuite::getId).contains(child.getId());
    }
}
