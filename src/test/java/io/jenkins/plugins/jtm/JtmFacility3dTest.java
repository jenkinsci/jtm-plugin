package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.TestRunService;
import io.jenkins.plugins.jtm.ui.facility3d.JtmExperimentalConfiguration;
import org.htmlunit.WebResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 3D test facility behind the experimental switch (/jtm/3d/, /jtm/runs/{id}/3d/). */
@ExtendWith(JtmJenkinsExtension.class)
public class JtmFacility3dTest {

    private TestRun run;

    @BeforeEach
    public void setUp(JenkinsRule j) {
        run = TestRunService.get().createAdHocRun("Nightly", "shop/nightly", 88, "main", "", List.of(), "u", "");
    }

    @Test
    public void offByDefault_pagesAnswer404(JenkinsRule j) throws Exception {
        assertThat(JtmExperimentalConfiguration.get().isFacility3d()).isFalse();
        assertThat(get(j, "jtm/3d/").getStatusCode()).isEqualTo(404);
        assertThat(get(j, "jtm/runs/" + run.getId() + "/3d/").getStatusCode()).isEqualTo(404);
        assertThat(get(j, "jtm/3d/assets/index-abc.js").getStatusCode()).isEqualTo(404);
    }

    @Test
    public void linksToThe3dView_onlyWhenSwitchedOn(JenkinsRule j) throws Exception {
        String runPage = get(j, "jtm/runs/" + run.getId() + "/").getContentAsString();
        String runList = get(j, "jtm/runs/").getContentAsString();
        assertThat(runPage).doesNotContain("Open in 3D");
        assertThat(runList).doesNotContain("3D archive");

        JtmExperimentalConfiguration.get().setFacility3d(true);
        runPage = get(j, "jtm/runs/" + run.getId() + "/").getContentAsString();
        runList = get(j, "jtm/runs/").getContentAsString();
        assertThat(runPage).containsPattern("href=\"/jenkins/jtm/runs/" + run.getId() + "/3d/\"[^>]*>(?:(?!</a>)[\\s\\S])*Open in 3D</a>");
        assertThat(runList).containsPattern("href=\"/jenkins/jtm/3d/\"[^>]*>(?:(?!</a>)[\\s\\S])*3D archive</a>");
    }

    @Test
    public void switchedOn_servesPageWithSettingsAndAssets(JenkinsRule j) throws Exception {
        assumeBuilt();
        JtmExperimentalConfiguration.get().setFacility3d(true);

        WebResponse archive = get(j, "jtm/3d/");
        assertThat(archive.getStatusCode()).isEqualTo(200);
        String html = archive.getContentAsString();
        assertThat(html).contains("<base href=\"/jenkins/jtm/3d/\">");
        assertThat(html).contains("<meta name=\"jtm-base\" content=\"/jenkins/jtm\">");
        assertThat(html).doesNotContain("jtm-run");

        String page = get(j, "jtm/runs/" + run.getId() + "/3d/").getContentAsString();
        assertThat(page).contains("<meta name=\"jtm-run\" content=\"" + run.getId() + "\">");
        assertThat(page.indexOf("<base ")).isLessThan(page.indexOf("<script"));

        Matcher script = Pattern.compile("src=\"\\./(assets/[^\"]+\\.js)\"").matcher(html);
        assertThat(script.find()).isTrue();
        WebResponse js = get(j, "jtm/3d/" + script.group(1));
        assertThat(js.getStatusCode()).isEqualTo(200);
        assertThat(js.getContentType()).isEqualTo("text/javascript");
        assertThat(js.getResponseHeaderValue("Cache-Control")).contains("immutable");
    }

    @Test
    public void switchedOn_rejectsOtherPathsAndUnknownRuns(JenkinsRule j) throws Exception {
        assumeBuilt();
        JtmExperimentalConfiguration.get().setFacility3d(true);
        assertThat(get(j, "jtm/3d/assets/..%2Findex.html").getStatusCode()).isEqualTo(404);
        assertThat(get(j, "jtm/3d/assets/missing-123.js").getStatusCode()).isEqualTo(404);
        assertThat(get(j, "jtm/3d/other").getStatusCode()).isEqualTo(404);
        assertThat(get(j, "jtm/runs/NOPE/3d/").getStatusCode()).isEqualTo(404);
        // without trailing slash the relative asset paths would break
        WebResponse noSlash = get(j, "jtm/runs/" + run.getId() + "/3d");
        assertThat(noSlash.getWebRequest().getUrl().getPath()).endsWith("/3d/");
    }

    @Test
    public void switchIsSavedInGlobalConfiguration(JenkinsRule j) throws Exception {
        JtmExperimentalConfiguration.get().setFacility3d(true);
        assertThat(new JtmExperimentalConfiguration().isFacility3d()).isTrue();
        j.configRoundtrip();
        assertThat(JtmExperimentalConfiguration.get().isFacility3d()).isTrue();
    }

    private static void assumeBuilt() {
        assumeTrue(JtmFacility3dTest.class.getResource("/io/jenkins/plugins/jtm/ui/facility3d/app/index.html") != null,
            "3D facility not built (-Djtm3d.skip)");
    }

    private static WebResponse get(JenkinsRule j, String path) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setPrintContentOnFailingStatusCode(false);
        wc.getOptions().setJavaScriptEnabled(false);
        return wc.getPage(j.getURL() + path).getWebResponse();
    }
}
