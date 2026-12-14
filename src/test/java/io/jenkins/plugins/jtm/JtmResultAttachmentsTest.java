package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.ResultAttachment;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.persistence.JtmAttachmentStore;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import org.htmlunit.FormEncodingType;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.WebResponse;
import org.htmlunit.util.KeyDataPair;
import org.htmlunit.util.NameValuePair;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Screenshots / logs / output via {@code publishJTMResults} and the REST API. */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmResultAttachmentsTest {

    /** 1x1 PNG. */
    private static final String PNG_BASE64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

    @Test
    public void pipelineStep_copiesAttachmentsAndOutput(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Checkout pays", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        String json = "{\"results\":[{\"testCaseId\":\"" + tc.getId() + "\",\"status\":\"FAILED\","
            + "\"errorMessage\":\"Error: boom\",\"systemOut\":\"checkout started\\\\n[[ATTACHMENT|x.png]]\\\\n\","
            + "\"systemErr\":\"warn\","
            + "\"attachments\":[\"shots/fail.png\",\"out/server.log\",\"out/trace.zip\",\"../../../etc/passwd.txt\",\"missing.png\"]}]}";
        WorkflowJob job = j.createProject(WorkflowJob.class, "jtm-publish-attachments");
        job.setDefinition(new CpsFlowDefinition("node {\n"
            + "  writeFile file: 'out/shots/fail.png', text: '" + PNG_BASE64 + "', encoding: 'Base64'\n"
            + "  writeFile file: 'out/server.log', text: 'GET /pay 500'\n"
            + "  writeFile file: 'out/trace.zip', text: 'zip'\n"
            + "  writeFile file: 'out/results.json', text: '" + json + "'\n"
            + "  publishJTMResults resultsFile: 'out/results.json'\n"
            + "}", true));

        WorkflowRun b = j.assertBuildStatusSuccess(job.scheduleBuild2(0));
        j.assertLogContains("Attachments: 2", b);
        j.assertLogContains("attachment not found in the workspace: ../../../etc/passwd.txt", b);
        j.assertLogContains("attachment not found in the workspace: missing.png", b);

        TestRun run = JtmStore.get().findRecentRuns(5).stream()
            .filter(r -> "jtm-publish-attachments".equals(r.getJobName())).findFirst().orElseThrow();
        TestCaseResult r = run.getResultFor(tc.getId()).orElseThrow();
        // "shots/fail.png" relative to the results file's folder, "out/server.log" relative to the workspace
        assertThat(r.getAttachments()).extracting(ResultAttachment::getName).containsExactly("fail.png", "server.log");
        assertThat(r.getSystemOut()).isEqualTo("checkout started");
        assertThat(r.getSystemErr()).isEqualTo("warn");
        assertThat(JtmAttachmentStore.find(run.getId(), tc.getId(), r.getAttachments().get(0).getFile())).isFile();
        // never changes the result
        assertThat(r.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);
    }

    @Test
    public void restUpload_appendsServesAndRejects(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Login", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        TestRun run = TestRunService.get().createAdHocRun("API run", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        TestRunService.get().addResult(run.getId(),
            new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.FAILED, 10), false);

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        String url = j.getURL() + "jtm/api/testruns/" + run.getId() + "/results/" + tc.getId() + "/attachments";

        WebResponse ok = upload(j, wc, url, "screen shot.png", java.util.Base64.getDecoder().decode(PNG_BASE64));
        assertThat(ok.getStatusCode()).as(ok.getContentAsString()).isEqualTo(201);
        assertThat(ok.getContentAsString()).contains("\"name\":\"screen shot.png\"").contains("\"type\":\"image\"")
            .contains("/jtm/runs/" + run.getId() + "/attachment/" + tc.getId() + "/0-screen_shot.png");
        assertThat(upload(j, wc, url, "app.log", "line".getBytes(StandardCharsets.UTF_8)).getStatusCode()).isEqualTo(201);

        assertThat(upload(j, wc, url, "evil.html", "<script>".getBytes(StandardCharsets.UTF_8)).getStatusCode()).isEqualTo(400);
        assertThat(upload(j, wc, url, "empty.log", new byte[0]).getStatusCode()).isEqualTo(400);
        String unknown = j.getURL() + "jtm/api/testruns/" + run.getId() + "/results/TC-NOPE/attachments";
        assertThat(upload(j, wc, unknown, "a.log", "x".getBytes(StandardCharsets.UTF_8)).getStatusCode()).isEqualTo(404);

        TestCaseResult r = JtmStore.get().findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(r.getAttachments()).extracting(ResultAttachment::getFile).containsExactly("0-screen_shot.png", "1-app.log");
        WebResponse served = wc.getPage(j.getURL() + "jtm/runs/" + run.getId() + "/attachment/" + tc.getId() + "/1-app.log")
            .getWebResponse();
        assertThat(served.getContentAsString()).isEqualTo("line");

        // replace=true drops the earlier files
        WebResponse replaced = upload(j, wc, url + "?replace=true", "only.log", "x".getBytes(StandardCharsets.UTF_8));
        assertThat(replaced.getStatusCode()).isEqualTo(201);
        r = JtmStore.get().findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(r.getAttachments()).extracting(ResultAttachment::getFile).containsExactly("0-only.log");
        assertThat(JtmAttachmentStore.find(run.getId(), tc.getId(), "0-screen_shot.png")).isNull();

        // without a crumb: refused
        WebRequest noCrumb = new WebRequest(new URL(url), HttpMethod.POST);
        assertThat(wc.getPage(noCrumb).getWebResponse().getStatusCode()).isEqualTo(403);
    }

    @Test
    public void rejectedReplaceUpload_keepsEarlierFiles(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Profile", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        TestRun run = TestRunService.get().createAdHocRun("Replace run", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        TestRunService.get().addResult(run.getId(),
            new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.FAILED, 10), false);
        TestRunService.get().addAttachment(run.getId(), tc.getId(), "old.log",
            new java.io.ByteArrayInputStream("o".getBytes(StandardCharsets.UTF_8)), false, "u");

        assertThatThrownBy(() -> TestRunService.get().addAttachment(run.getId(), tc.getId(), "empty.log",
            new java.io.ByteArrayInputStream(new byte[0]), true, "u"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Empty");
        byte[] tooLarge = new byte[(int) JtmAttachmentStore.MAX_FILE_BYTES + 1];
        assertThatThrownBy(() -> TestRunService.get().addAttachment(run.getId(), tc.getId(), "big.log",
            new java.io.ByteArrayInputStream(tooLarge), true, "u"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("larger");

        TestCaseResult r = JtmStore.get().findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(r.getAttachments()).extracting(ResultAttachment::getFile).containsExactly("0-old.log");
        assertThat(JtmAttachmentStore.find(run.getId(), tc.getId(), "0-old.log")).isFile();
        // no leftovers from the rejected uploads
        assertThat(JtmAttachmentStore.resultDir(run.getId(), tc.getId()).list()).containsExactly("0-old.log");
        assertThat(JtmAttachmentStore.resultDir(run.getId(), tc.getId()).getParentFile().list())
            .containsExactly(tc.getId());
    }

    @Test
    public void restUpsert_ignoresAttachmentListAndKeepsStoredFiles(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Search", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        TestRun run = TestRunService.get().createAdHocRun("Upsert run", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        TestRunService.get().addResult(run.getId(),
            new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.FAILED, 10), false);
        TestRunService.get().addAttachment(run.getId(), tc.getId(), "kept.log",
            new java.io.ByteArrayInputStream("k".getBytes(StandardCharsets.UTF_8)), false, "u");

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        String body = "{\"id\":\"" + run.getId() + "\",\"name\":\"Upsert run\",\"results\":[{\"testCaseId\":\"" + tc.getId()
            + "\",\"status\":\"FAILED\",\"systemOut\":\"" + "x".repeat(70 * 1024) + "\","
            + "\"attachments\":[{\"name\":\"fake.png\",\"file\":\"9-fake.png\",\"kind\":\"IMAGE\",\"size\":1}]}]}";
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/api/testruns/create"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setRequestBody(body);
        crumb(j, req);
        assertThat(wc.getPage(req).getWebResponse().getStatusCode()).isEqualTo(201);

        TestCaseResult r = JtmStore.get().findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(r.getAttachments()).extracting(ResultAttachment::getName).containsExactly("kept.log");
        assertThat(r.getSystemOut()).startsWith("… (").hasSizeLessThan(66 * 1024);
    }

    @Test
    public void replacingOrUnlinkingResult_removesItsFiles(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Basket", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        TestRun run = TestRunService.get().createAdHocRun("Cleanup run", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        TestRunService.get().addResult(run.getId(),
            new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.FAILED, 10), false);
        TestRunService.get().addAttachment(run.getId(), tc.getId(), "first.log",
            new java.io.ByteArrayInputStream("1".getBytes(StandardCharsets.UTF_8)), false, "u");
        assertThat(JtmAttachmentStore.find(run.getId(), tc.getId(), "0-first.log")).isFile();

        // a new result without files (e.g. manual status change) replaces the old one
        TestRunService.get().addResult(run.getId(),
            new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.PASSED, 10), false);
        assertThat(JtmAttachmentStore.find(run.getId(), tc.getId(), "0-first.log")).isNull();

        TestRunService.get().addAttachment(run.getId(), tc.getId(), "second.log",
            new java.io.ByteArrayInputStream("2".getBytes(StandardCharsets.UTF_8)), false, "u");
        assertThat(JtmAttachmentStore.find(run.getId(), tc.getId(), "0-second.log")).isFile();
        TestRunService.get().removeLinkedTestCase(run.getId(), tc.getId(), "u");
        assertThat(JtmAttachmentStore.resultDir(run.getId(), tc.getId())).doesNotExist();
    }

    @Test
    public void restUpsert_dropsFilesOfResultsLeftOut(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Wishlist", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        TestRun run = TestRunService.get().createAdHocRun("Upsert drop", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        TestRunService.get().addAttachment(run.getId(), tc.getId(), "gone.log",
            new java.io.ByteArrayInputStream("g".getBytes(StandardCharsets.UTF_8)), false, "u");

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/api/testruns/create"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setRequestBody("{\"id\":\"" + run.getId() + "\",\"name\":\"Upsert drop\",\"results\":[]}");
        crumb(j, req);
        assertThat(wc.getPage(req).getWebResponse().getStatusCode()).isEqualTo(201);
        assertThat(JtmAttachmentStore.resultDir(run.getId(), tc.getId())).doesNotExist();
    }

    @Test
    public void restUpsert_keepsTriageOfExistingResult(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Checkout", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        TestRun run = TestRunService.get().createAdHocRun("Upsert triage", "manual", 1, "", "n", List.of(tc.getId()), "u", "");
        TestCaseResult failed = new TestCaseResult(tc.getId(), TestCaseResult.TestResultStatus.FAILED, 10);
        failed.setTriageState(TestCaseResult.TriageState.INVESTIGATED);
        failed.setTriageNote("PSP down");
        failed.setTriageBy("alice");
        TestRunService.get().addResult(run.getId(), failed, false);

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/api/testruns"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setRequestBody("{\"id\":\"" + run.getId() + "\",\"name\":\"Upsert triage\",\"results\":[{\"testCaseId\":\""
            + tc.getId() + "\",\"status\":\"FAILED\"}]}");
        crumb(j, req);
        assertThat(wc.getPage(req).getWebResponse().getStatusCode()).isEqualTo(201);

        TestCaseResult r = JtmStore.get().findRunById(run.getId()).orElseThrow().getResultFor(tc.getId()).orElseThrow();
        assertThat(r.getTriageState()).isEqualTo(TestCaseResult.TriageState.INVESTIGATED);
        assertThat(r.getTriageNote()).isEqualTo("PSP down");
        assertThat(r.getTriageBy()).isEqualTo("alice");
    }

    @Test
    public void restUpsert_nullResults_isBadRequest(JenkinsRule j) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        for (String results : List.of("null", "[null]")) {
            WebRequest req = new WebRequest(new URL(j.getURL() + "jtm/api/testruns/create"), HttpMethod.POST);
            req.setAdditionalHeader("Content-Type", "application/json");
            req.setRequestBody("{\"name\":\"Broken\",\"results\":" + results + "}");
            crumb(j, req);
            WebResponse rsp = wc.getPage(req).getWebResponse();
            assertThat(rsp.getStatusCode()).as(rsp.getContentAsString()).isEqualTo(400);
            assertThat(rsp.getContentAsString()).contains("results must be a list");
        }
    }

    private static void crumb(JenkinsRule j, WebRequest req) {
        var issuer = j.jenkins.getCrumbIssuer();
        req.setAdditionalHeader(issuer.getCrumbRequestField(), issuer.getCrumb());
    }

    private static WebResponse upload(JenkinsRule j, JenkinsRule.WebClient wc, String url, String name, byte[] data)
            throws Exception {
        File f = Files.createTempFile("jtm-upload", ".bin").toFile();
        Files.write(f.toPath(), data);
        WebRequest req = new WebRequest(new URL(url), HttpMethod.POST);
        req.setEncodingType(FormEncodingType.MULTIPART);
        List<NameValuePair> params = new ArrayList<>();
        params.add(new KeyDataPair("file", f, name, "application/octet-stream", StandardCharsets.UTF_8));
        req.setRequestParameters(params);
        crumb(j, req);
        return wc.getPage(req).getWebResponse();
    }
}
