package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCase;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestCaseService;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.ui.actions.JobLinks;
import org.htmlunit.Page;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockFolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Links from runs and test cases to their Jenkins job, also for jobs in folders. */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmJobLinksTest {

    @Test
    public void runOfJobInFolder_linksToNestedJobUrl(JenkinsRule j) throws Exception {
        TestCase tc = TestCaseService.get().createTestCase(
            "Folder publish", TestCase.TestCaseType.AUTOMATED, TestCase.Priority.HIGH, "user");
        MockFolder folder = j.createFolder("team");
        WorkflowJob job = folder.createProject(WorkflowJob.class, "build");
        String json = "{\"results\":[{\"testCaseId\":\"" + tc.getId() + "\",\"status\":\"PASSED\"}]}";
        job.setDefinition(new CpsFlowDefinition(
            "node { writeFile file: 'results.json', text: '" + json
                + "'; publishJTMResults resultsFile: 'results.json' }", true));
        j.assertBuildStatusSuccess(job.scheduleBuild2(0));

        List<TestRun> runs = TestRunService.get().findRecent(10);
        assertThat(runs).extracting(TestRun::getJobName).containsExactly("team/build");
        String runId = runs.get(0).getId();

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        for (String url : List.of("jtm/", "jtm/runs/", "jtm/runs/" + runId + "/")) {
            String html = content(wc, j, url);
            assertThat(html).as(url).contains("href=\"/jenkins/job/team/job/build/\"");
            assertThat(html).as(url).doesNotContain("/job/team/build");
        }
    }

    @Test
    public void manualRun_isNotLinked(JenkinsRule j) throws Exception {
        TestRun run = TestRunService.get().createAdHocRun(
            "Exploratory", "manual", 1, "main", "", List.of(), "u", "");

        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        for (String url : List.of("jtm/", "jtm/runs/", "jtm/runs/" + run.getId() + "/")) {
            String html = content(wc, j, url);
            assertThat(html).as(url).contains("manual");
            assertThat(html).as(url).doesNotContain("/job/manual");
        }
    }

    @Test
    public void url_resolvesOnlyExistingJobs(JenkinsRule j) throws Exception {
        j.createFreeStyleProject("top");
        j.createFolder("team").createProject(WorkflowJob.class, "build");

        assertThat(JobLinks.url("top")).isEqualTo("job/top/");
        assertThat(JobLinks.url("team/build")).isEqualTo("job/team/job/build/");
        assertThat(JobLinks.url("build")).isNull();
        assertThat(JobLinks.url("manual")).isNull();
        assertThat(JobLinks.url("")).isNull();
        assertThat(JobLinks.url(null)).isNull();
    }

    private static String content(JenkinsRule.WebClient wc, JenkinsRule j, String url) throws Exception {
        Page page = wc.getPage(j.getURL() + url);
        assertThat(page.getWebResponse().getStatusCode()).as(url).isEqualTo(200);
        return page.getWebResponse().getContentAsString();
    }
}
