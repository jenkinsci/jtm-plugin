package io.jenkins.plugins.jtm.export;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class ExportHtmlEscapeTest {

    @Test
    public void nullAndEmpty_returnEmpty() {
        assertThat(ExportHtmlEscape.text(null)).isEmpty();
        assertThat(ExportHtmlEscape.text("")).isEmpty();
    }

    @Test
    public void escapesHtmlSpecialCharacters() {
        assertThat(ExportHtmlEscape.text("<a href=\"x\">Tom & Jerry's</a>"))
            .isEqualTo("&lt;a href=&quot;x&quot;&gt;Tom &amp; Jerry&#39;s&lt;/a&gt;");
    }

    @Test
    public void leavesPlainTextAndUnicodeUntouched() {
        assertThat(ExportHtmlEscape.text("Größe ✓ 100%")).isEqualTo("Größe ✓ 100%");
    }
}
