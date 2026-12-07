package io.jenkins.plugins.jtm;

import hudson.FilePath;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleProject;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.Result;
import hudson.model.StringParameterDefinition;
import hudson.model.StringParameterValue;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import io.jenkins.plugins.jtm.postbuild.JtmImportJUnitRecorder;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end for the freestyle post-build step: workspace file → imported results.
 */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmImportJUnitRecorderTest {

    private TestCaseService service;
    private JtmStore store;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        service = TestCaseService.get();
        store = JtmStore.get();
    }

    private static TestBuilder writeSampleJUnitFile(String xml) {
        return new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                throws InterruptedException, java.io.IOException {
                FilePath ws = build.getWorkspace();
                assertThat(ws).isNotNull();
                ws.child("target/surefire-reports").mkdirs();
                ws.child("target/surefire-reports/TEST-sample.xml").write(xml, StandardCharsets.UTF_8.name());
                return true;
            }
        };
    }

    @Test
    public void postBuild_importsJUnitIntoNewRun(JenkinsRule j) throws Exception {
        service.createTestCaseWithFixedId(
            "TC-JUNIT-IMPORT-1", "JUnit one", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "it");
        service.createTestCaseWithFixedId(
            "TC-JUNIT-IMPORT-2", "JUnit two", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.MEDIUM, "it");

        String xml;
        try (InputStream in = JtmImportJUnitRecorderTest.class.getResourceAsStream("/fixtures/sample-junit-jtm.xml")) {
            assertThat(in).isNotNull();
            xml = IOUtils.toString(in, StandardCharsets.UTF_8);
        }

        FreeStyleProject p = j.createFreeStyleProject("jtm-import-junit");
        p.getBuildersList().add(writeSampleJUnitFile(xml));
        p.getPublishersList().add(new JtmImportJUnitRecorder(
            "target/surefire-reports/TEST-sample.xml",
            "",
            "",
            "",
            false));

        j.assertBuildStatusSuccess(p.scheduleBuild2(0));

        List<TestRun> recent = store.findRecentRuns(20);
        Optional<TestRun> imported = recent.stream()
            .filter(r -> "jtm-import-junit".equals(r.getJobName()))
            .findFirst();
        assertThat(imported).isPresent();
        TestRun run = imported.get();
        TestCaseResult r1 = run.getResultFor("TC-JUNIT-IMPORT-1").orElseThrow();
        TestCaseResult r2 = run.getResultFor("TC-JUNIT-IMPORT-2").orElseThrow();
        assertThat(r1.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.PASSED);
        assertThat(r2.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);
    }

    @Test
    public void postBuild_configuredProjectScope_winsOverTestsuiteName(JenkinsRule j) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<testsuite name=\"shop.SuiteIT\" tests=\"1\">\n"
            + "  <testcase classname=\"shop.SuiteIT\" name=\"Configured project scope applies\" time=\"0.1\"/>\n"
            + "</testsuite>\n";

        FreeStyleProject p = j.createFreeStyleProject("jtm-import-project-scope");
        p.getBuildersList().add(writeSampleJUnitFile(xml));
        p.getPublishersList().add(new JtmImportJUnitRecorder(
            "target/surefire-reports/TEST-sample.xml",
            "",
            "",
            "Webshop",
            true));

        j.assertBuildStatusSuccess(p.scheduleBuild2(0));

        TestRun run = store.findRecentRuns(20).stream()
            .filter(r -> "jtm-import-project-scope".equals(r.getJobName()))
            .findFirst()
            .orElseThrow();
        assertThat(run.getProjectScope()).isEqualTo("Webshop");

        TestCase created = service.findAll().stream()
            .filter(tc -> "Configured project scope applies".equals(tc.getTitle()))
            .findFirst()
            .orElseThrow();
        assertThat(created.getProjectScope()).isEqualTo("Webshop");
        assertThat(run.getResultFor(created.getId())).isPresent();

        // A second import reuses the test case by title within the configured project.
        j.assertBuildStatusSuccess(p.scheduleBuild2(0));
        assertThat(service.findAll().stream()
            .filter(tc -> "Configured project scope applies".equals(tc.getTitle())))
            .hasSize(1);
    }

    @Test
    public void postBuild_withoutCreateMissing_doesNotAllocateTestCaseIds(JenkinsRule j) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<testsuite name=\"shop.NoCreateIT\" tests=\"1\">\n"
            + "  <testcase classname=\"shop.NoCreateIT\" name=\"Unknown case without id\" time=\"0.1\"/>\n"
            + "</testsuite>\n";

        FreeStyleProject p = j.createFreeStyleProject("jtm-import-no-create");
        p.getBuildersList().add(writeSampleJUnitFile(xml));
        p.getPublishersList().add(new JtmImportJUnitRecorder(
            "target/surefire-reports/TEST-sample.xml",
            "",
            "",
            "",
            false));

        String before = store.generateTestCaseId();
        j.assertBuildStatusSuccess(p.scheduleBuild2(0));
        String after = store.generateTestCaseId();

        // No TC id was consumed by the import: only our own two calls advanced the counter.
        assertThat(Long.parseLong(after.substring(3))).isEqualTo(Long.parseLong(before.substring(3)) + 1);

        TestRun run = store.findRecentRuns(20).stream()
            .filter(r -> "jtm-import-no-create".equals(r.getJobName()))
            .findFirst()
            .orElseThrow();
        assertThat(run.getResults())
            .extracting(TestCaseResult::getTestCaseId)
            .containsExactly("AUTO-shop.NoCreateIT_Unknown_case_without_id");
        assertThat(service.findAll())
            .noneMatch(tc -> "Unknown case without id".equals(tc.getTitle()));
    }

    @Test
    public void postBuild_missingFile_marksUnstable(JenkinsRule j) throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("jtm-import-missing");
        p.getPublishersList().add(new JtmImportJUnitRecorder(
            "target/surefire-reports/DOES-NOT-EXIST.xml",
            "",
            "",
            "",
            false));

        j.assertBuildStatus(Result.UNSTABLE, p.scheduleBuild2(0).get());
    }

    @Test
    public void postBuild_expandsParameterizedRunName(JenkinsRule j) throws Exception {
        String xml;
        try (InputStream in = JtmImportJUnitRecorderTest.class.getResourceAsStream("/fixtures/sample-junit-jtm.xml")) {
            assertThat(in).isNotNull();
            xml = IOUtils.toString(in, StandardCharsets.UTF_8);
        }

        FreeStyleProject p = j.createFreeStyleProject("jtm-import-params");
        p.addProperty(new ParametersDefinitionProperty(
            new StringParameterDefinition("version", "0.0.0")
        ));
        p.getBuildersList().add(writeSampleJUnitFile(xml));
        p.getPublishersList().add(new JtmImportJUnitRecorder(
            "target/surefire-reports/TEST-sample.xml",
            "",
            "Release ${version}",
            "",
            false));

        j.assertBuildStatusSuccess(
            p.scheduleBuild2(0, new ParametersAction(new StringParameterValue("version", "1.2.3"))));

        List<TestRun> recent = store.findRecentRuns(20);
        Optional<TestRun> imported = recent.stream()
            .filter(r -> "jtm-import-params".equals(r.getJobName()))
            .findFirst();
        assertThat(imported).isPresent();
        assertThat(imported.get().getName()).isEqualTo("Release 1.2.3");
    }
}
