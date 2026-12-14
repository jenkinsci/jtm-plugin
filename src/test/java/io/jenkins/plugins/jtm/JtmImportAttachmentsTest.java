package io.jenkins.plugins.jtm;

import hudson.FilePath;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import io.jenkins.plugins.jtm.core.domain.ResultAttachment;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.persistence.JtmAttachmentStore;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import io.jenkins.plugins.jtm.postbuild.JtmImportJUnitRecorder;
import org.apache.commons.io.IOUtils;
import org.htmlunit.WebResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;

/** JUnit import copies screenshots / logs of failures from the workspace and serves them. */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmImportAttachmentsTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 0};

    @Test
    public void failureAttachments_areCopiedShownAndServed(JenkinsRule j) throws Exception {
        File outside = Files.createTempFile("jtm-secret", ".txt").toFile();
        Files.writeString(outside.toPath(), "secret");
        FreeStyleProject p = j.createFreeStyleProject("e2e");
        p.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                    throws InterruptedException, java.io.IOException {
                FilePath ws = build.getWorkspace();
                ws.child("test-results/pay").mkdirs();
                ws.child("test-results/pay/test-failed-1.png").write().write(PNG);
                ws.child("test-results/pay/server.log").write("GET /pay 500", "UTF-8");
                ws.child("test-results/pay/trace.zip").write("zip", "UTF-8");
                ws.child("reports").mkdirs();
                ws.child("reports/junit.xml").write("<?xml version=\"1.0\"?><testsuite name=\"cart.spec.ts\">"
                    + "<testcase classname=\"cart.spec.ts\" name=\"pays\"><failure>Error: boom\n    at x (/w/a.ts:1:1)</failure>"
                    + "<system-out>[[ATTACHMENT|../test-results/pay/test-failed-1.png]]\n"
                    + "[[ATTACHMENT|" + ws.child("test-results/pay/server.log").getRemote() + "]]\n"
                    + "[[ATTACHMENT|../test-results/pay/trace.zip]]\n"
                    + "[[ATTACHMENT|../../" + outside.getName() + "]]\n"
                    + "[[ATTACHMENT|" + outside.getAbsolutePath() + "]]\n"
                    + "checkout started</system-out></testcase>"
                    + "<testcase classname=\"cart.spec.ts\" name=\"lists\"/></testsuite>", "UTF-8");
                return true;
            }
        });
        p.getPublishersList().add(new JtmImportJUnitRecorder("reports/junit.xml", "", "", "", true));
        FreeStyleBuild b = j.assertBuildStatusSuccess(p.scheduleBuild2(0));
        j.assertLogContains("attachments: 2", b);

        TestRun run = JtmStore.get().findRecentRuns(5).stream().filter(r -> "e2e".equals(r.getJobName())).findFirst().orElseThrow();
        TestCaseResult failed = run.getResults().stream().filter(TestCaseResult::isFailure).findFirst().orElseThrow();
        assertThat(failed.getErrorMessage()).isEqualTo("Error: boom");
        assertThat(failed.getSystemOut()).contains("checkout started");
        assertThat(failed.getAttachments()).extracting(ResultAttachment::getName).containsExactly("test-failed-1.png", "server.log");
        assertThat(failed.getAttachments()).extracting(ResultAttachment::getKind)
            .containsExactly(ResultAttachment.Kind.IMAGE, ResultAttachment.Kind.LOG);

        // served, sandboxed
        String base = j.getURL() + "jtm/runs/" + run.getId() + "/attachment/" + failed.getTestCaseId() + "/";
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        WebResponse img = wc.getPage(base + failed.getAttachments().get(0).getFile()).getWebResponse();
        assertThat(img.getStatusCode()).isEqualTo(200);
        assertThat(img.getContentType()).isEqualTo("image/png");
        assertThat(img.getResponseHeaderValue("Content-Security-Policy")).startsWith("sandbox");
        assertThat(img.getResponseHeaderValue("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(wc.getPage(base + failed.getAttachments().get(1).getFile()).getWebResponse().getContentAsString())
            .isEqualTo("GET /pay 500");
        assertThat(wc.getPage(base + "..%2F..%2Fconfig.xml").getWebResponse().getStatusCode()).isEqualTo(404);
        assertThat(wc.getPage(base + "nope.png").getWebResponse().getStatusCode()).isEqualTo(404);

        // run view: details with screenshot and output; JSON for the 3D facility
        String html = IOUtils.toString(new URL(j.getURL() + "jtm/runs/" + run.getId() + "/"), StandardCharsets.UTF_8);
        assertThat(html).contains("Details · 1 screenshot · output · 1 log").contains("checkout started")
            .contains("/attachment/" + failed.getTestCaseId() + "/0-test-failed-1.png");
        String json = IOUtils.toString(new URL(j.getURL() + "jtm/runs/" + run.getId() + "/json"), StandardCharsets.UTF_8);
        assertThat(json).contains("\"url\":\"runs/" + run.getId() + "/attachment/" + failed.getTestCaseId() + "/0-test-failed-1.png\"")
            .contains("\"type\":\"image\"");

        // deleting the run removes its files
        File dir = JtmAttachmentStore.resultDir(run.getId(), failed.getTestCaseId());
        assertThat(dir).isDirectory();
        TestRunService.get().deleteRun(run.getId(), "u");
        assertThat(dir).doesNotExist();
    }

    @Test
    public void casesWithTheSameId_laterPassDoesNotHideFailureOrItsAttachments(JenkinsRule j) throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("param");
        p.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                    throws InterruptedException, java.io.IOException {
                FilePath ws = build.getWorkspace();
                ws.child("shot.png").write().write(PNG);
                ws.child("junit.xml").write("<?xml version=\"1.0\"?><testsuite name=\"s\">"
                    + "<testcase classname=\"P\" name=\"TC-PARAM-1\"><failure>Error: boom</failure>"
                    + "<system-out>[[ATTACHMENT|shot.png]]</system-out></testcase>"
                    + "<testcase classname=\"P\" name=\"TC-PARAM-1\"/></testsuite>", "UTF-8");
                return true;
            }
        });
        p.getPublishersList().add(new JtmImportJUnitRecorder("junit.xml", "", "", "", true));
        j.assertBuildStatusSuccess(p.scheduleBuild2(0));

        TestRun run = JtmStore.get().findRecentRuns(5).stream().filter(r -> "param".equals(r.getJobName())).findFirst().orElseThrow();
        assertThat(run.getResults()).hasSize(1);
        TestCaseResult r = run.getResultFor("TC-PARAM-1").orElseThrow();
        assertThat(r.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);
        assertThat(r.getErrorMessage()).isEqualTo("Error: boom");
        assertThat(r.getAttachments()).extracting(ResultAttachment::getName).containsExactly("shot.png");
        assertThat(new File(JtmAttachmentStore.resultDir(run.getId(), "TC-PARAM-1"), r.getAttachments().get(0).getFile())).isFile();
    }
}
