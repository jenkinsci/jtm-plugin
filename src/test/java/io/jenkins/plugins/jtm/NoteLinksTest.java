package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.ui.actions.NoteLinks;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Links in analysis notes; same cases as noteLinks() in run-detail.js and the 3D facility. */
public class NoteLinksTest {

    private static List<String> show(String note) {
        return NoteLinks.of(note).stream().map(l -> l.getLabel() + " " + l.getUrl()).collect(Collectors.toList());
    }

    @Test
    public void ticketsIssuesAndPages() {
        assertThat(show("PSP down, see https://jira.example.com/browse/PAY-123."))
            .containsExactly("PAY-123 https://jira.example.com/browse/PAY-123");
        assertThat(show("(https://github.com/acme/shop/issues/91) and https://gitlab.example.com/g/p/-/merge_requests/7/diffs"))
            .containsExactly("#91 https://github.com/acme/shop/issues/91",
                "#7 https://gitlab.example.com/g/p/-/merge_requests/7/diffs");
        assertThat(show("https://wiki.example.com/x/Payment_(gateway)"))
            .containsExactly("wiki.example.com/…/Payment_(gateway) https://wiki.example.com/x/Payment_(gateway)");
        assertThat(show("https://jira.example.com/secure/RapidBoard.jspa?rapidView=1&selectedIssue=PAY-9"))
            .containsExactly("PAY-9 https://jira.example.com/secure/RapidBoard.jspa?rapidView=1&selectedIssue=PAY-9");
        assertThat(show("https://www.example.com/")).containsExactly("example.com https://www.example.com/");
        assertThat(show("https://example.com/runbook")).containsExactly("example.com/runbook https://example.com/runbook");
    }

    @Test
    public void onlyHttpLinks_noDuplicates_atMostFive() {
        assertThat(show("javascript:alert(1) data:text/html,x ftp://x/y file:///etc/passwd")).isEmpty();
        assertThat(show("https://a.example/PAY-1 again https://a.example/PAY-1")).hasSize(1);
        assertThat(show("https://a.example/1 https://a.example/2 https://a.example/3 https://a.example/4 "
            + "https://a.example/5 https://a.example/6")).hasSize(5);
        assertThat(show(null)).isEmpty();
        assertThat(show("no link here")).isEmpty();
        // a quote or angle bracket ends the link, so it can never leave the attribute
        assertThat(show("https://x.example/a\"onmouseover=alert(1)")).containsExactly("x.example/a https://x.example/a");
        assertThat(show("<https://x.example/b>")).containsExactly("x.example/b https://x.example/b");
        // characters java.net.URI rejects but browsers accept
        assertThat(show("https://x.example/q?a=1|2")).containsExactly("x.example/q https://x.example/q?a=1|2");
    }
}
