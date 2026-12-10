package io.jenkins.plugins.jtm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult.TestResultStatus;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.core.service.TestSuiteService;
import org.htmlunit.WebResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Read-only run JSON for clients outside the Jelly UI (3D facility). */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmRunJsonTest {

    private TestRunService runs;
    private TestCase checkout;
    private TestCase login;
    private TestRun previous;
    private TestRun current;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        TestCaseService cases = TestCaseService.get();
        runs = TestRunService.get();
        checkout = cases.createTestCase("payWithCard", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of("payment"), List.of(), "u", "com.shop.CheckoutTest");
        login = cases.createTestCase("loginWorks", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH,
            "", List.of(), List.of(), "u", "com.shop.LoginTest");
        var suite = TestSuiteService.get().createSuite("Authentication", null, "u");
        TestSuiteService.get().assignTestCase(suite.getId(), login.getId(), "u");

        previous = runs.createAdHocRun("Nightly", "shop/nightly", 87, "main", "", List.of(), "u", "");
        runs.addResult(previous.getId(), new TestCaseResult(checkout.getId(), TestResultStatus.PASSED, 5L), false);

        current = runs.createAdHocRun("Nightly", "shop/nightly", 88, "main", "", List.of(), "u", "");
        TestCaseResult f = new TestCaseResult(checkout.getId(), TestResultStatus.FAILED, 1200L);
        f.setErrorMessage("Expected status code <200> but was <500>.");
        f.setTriageState(TestCaseResult.TriageState.INVESTIGATED);
        f.setTriageNote("PSP sandbox down");
        runs.addResult(current.getId(), f, false);
        runs.addResult(current.getId(), new TestCaseResult(login.getId(), TestResultStatus.PASSED, 30L), false);
    }

    @Test
    public void list_hasSummariesWithCounts(JenkinsRule j) throws Exception {
        JsonNode body = get(j, "jtm/runs/json");
        JsonNode run = find(body.get("runs"), "id", current.getId());
        assertThat(run).isNotNull();
        assertThat(run.get("jobName").asText()).isEqualTo("shop/nightly");
        assertThat(run.get("buildNumber").asInt()).isEqualTo(88);
        assertThat(run.get("counts").get("total").asInt()).isEqualTo(2);
        assertThat(run.get("counts").get("failed").asInt()).isEqualTo(1);
        assertThat(run.get("counts").get("passed").asInt()).isEqualTo(1);
        assertThat(run.has("results")).isFalse();
        assertThat(get(j, "jtm/runs/json?limit=1").get("runs").size()).isEqualTo(1);
    }

    @Test
    public void detail_hasTitleGroupHistoryAndAnalysis(JenkinsRule j) throws Exception {
        JsonNode run = get(j, "jtm/runs/" + current.getId() + "/json");
        assertThat(run.get("id").asText()).isEqualTo(current.getId());
        JsonNode pay = find(run.get("results"), "testCaseId", checkout.getId());
        assertThat(pay.get("title").asText()).isEqualTo("payWithCard");
        assertThat(pay.get("group").asText()).isEqualTo("com.shop.CheckoutTest"); // project = JUnit testsuite
        assertThat(pay.get("status").asText()).isEqualTo("FAILED");
        assertThat(pay.get("errorMessage").asText()).contains("<500>");
        assertThat(pay.get("triageState").asText()).isEqualTo("INVESTIGATED");
        assertThat(pay.get("triageNote").asText()).isEqualTo("PSP sandbox down");
        assertThat(pay.get("tags").get(0).asText()).isEqualTo("payment");
        assertThat(pay.get("history")).hasSize(1);
        assertThat(pay.get("history").get(0).get("buildNumber").asInt()).isEqualTo(87);
        assertThat(pay.get("history").get(0).get("status").asText()).isEqualTo("PASSED");

        JsonNode log = find(run.get("results"), "testCaseId", login.getId());
        assertThat(log.get("group").asText()).isEqualTo("Authentication"); // suite wins over project
        assertThat(log.get("history")).isEmpty();
    }

    @Test
    public void detail_ofTheOlderRun_hasNoNewerHistory(JenkinsRule j) throws Exception {
        JsonNode run = get(j, "jtm/runs/" + previous.getId() + "/json");
        assertThat(find(run.get("results"), "testCaseId", checkout.getId()).get("history")).isEmpty();
    }

    @Test
    public void resultsWithoutTestCaseId_areSkipped(JenkinsRule j) throws Exception {
        TestRun broken = runs.createAdHocRun("Broken", "shop/nightly", 89, "main", "", List.of(), "u", "");
        TestRun stored = io.jenkins.plugins.jtm.persistence.JtmStore.get().findRunById(broken.getId()).orElseThrow();
        // As POST /jtm/api/testruns accepts it: a result without testCaseId
        TestCaseResult noId = new ObjectMapper().readValue("{\"status\":\"FAILED\"}", TestCaseResult.class);
        stored.setResults(List.of(noId));
        io.jenkins.plugins.jtm.persistence.JtmStore.get().saveRun(stored);
        JsonNode run = get(j, "jtm/runs/" + broken.getId() + "/json");
        assertThat(run.get("results")).isEmpty();
        assertThat(run.get("counts").get("total").asInt()).isEqualTo(1);
        // Adding a result to such a run (API upsert, re-import) must not fail either
        runs.addResult(broken.getId(), new TestCaseResult(checkout.getId(), TestResultStatus.PASSED, 1L), false);
        assertThat(get(j, "jtm/runs/" + broken.getId() + "/json").get("results")).hasSize(1);
    }

    @Test
    public void unknownRun_is404(JenkinsRule j) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        assertThat(wc.getPage(j.getURL() + "jtm/runs/NOPE/json").getWebResponse().getStatusCode()).isEqualTo(404);
    }

    private static JsonNode get(JenkinsRule j, String path) throws Exception {
        WebResponse wr = j.createWebClient().goTo(path, "application/json").getWebResponse();
        assertThat(wr.getStatusCode()).isEqualTo(200);
        return new ObjectMapper().readTree(wr.getContentAsString());
    }

    private static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.get(field).asText())) return n;
        }
        return null;
    }
}
