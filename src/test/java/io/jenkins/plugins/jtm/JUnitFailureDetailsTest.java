package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.postbuild.JUnitXmlImportParser;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Error message vs. stack trace, test output and attachment paths from JUnit XML. */
public class JUnitFailureDetailsTest {

    private static JUnitXmlImportParser.ParseResult parse(String testcases) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuite name=\"s\">" + testcases + "</testsuite>";
        return JUnitXmlImportParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void surefire_messageIsTheExceptionLine_stackTraceTheBody() throws Exception {
        var c = parse("<testcase classname=\"com.shop.CheckoutTest\" name=\"pay\">"
            + "<failure message=\"expected: &lt;200&gt; but was: &lt;500&gt;\" type=\"org.opentest4j.AssertionFailedError\">"
            + "org.opentest4j.AssertionFailedError: expected: &lt;200&gt; but was: &lt;500&gt;\n"
            + "\tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:55)\n"
            + "\tat com.shop.CheckoutTest.pay(CheckoutTest.java:42)\n"
            + "</failure><system-out>[[ATTACHMENT|target/shots/pay.png]]\nstarting</system-out>"
            + "<system-err>WARN slow PSP</system-err></testcase>").getCases().get(0);
        TestCaseResult r = c.getResult();
        assertThat(r.getErrorMessage()).isEqualTo("org.opentest4j.AssertionFailedError: expected: <200> but was: <500>");
        assertThat(r.getStackTrace()).startsWith("org.opentest4j.AssertionFailedError").contains("CheckoutTest.java:42");
        assertThat(r.getSystemOut()).isEqualTo("starting"); // attachment line removed
        assertThat(r.getSystemErr()).isEqualTo("WARN slow PSP");
        assertThat(c.getAttachmentPaths()).containsExactly("target/shots/pay.png");
    }

    @Test
    public void casesWithTheSameId_keepTheWorstResult() throws Exception {
        var parsed = parse("<testcase classname=\"P\" name=\"TC-0042\" time=\"1\"/>"
            + "<testcase classname=\"P\" name=\"TC-0042\" time=\"2\"><failure>Error: boom</failure>"
            + "<system-out>[[ATTACHMENT|a.png]]</system-out></testcase>"
            + "<testcase classname=\"P\" name=\"other\"/>"
            + "<testcase classname=\"P\" name=\"TC-0042\" time=\"3\"><failure>Error: later</failure>"
            + "<system-out>[[ATTACHMENT|b.png]]</system-out></testcase>"
            + "<testcase classname=\"P\" name=\"TC-0042\"/>");
        parsed.mergeCasesWithSameTestCaseId();
        assertThat(parsed.getCases()).hasSize(2);
        var c = parsed.getCases().get(0);
        TestCaseResult r = c.getResult();
        assertThat(r.getTestCaseId()).isEqualTo("TC-0042");
        assertThat(r.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);
        assertThat(r.getErrorMessage()).isEqualTo("Error: boom");
        assertThat(r.getDurationMs()).isEqualTo(6000);
        assertThat(r.getComment()).isEqualTo("4 JUnit testcases with this id: 2 passed, 2 failed");
        assertThat(c.getAttachmentPaths()).containsExactly("a.png", "b.png");
        assertThat(parsed.getCases().get(1).getDisplayTitle()).isEqualTo("other");
    }

    @Test
    public void sameCauseInTwoTests_getsTheSameMessage() throws Exception {
        String frame = "\tat com.shop.%s(%s.java:%d)\n";
        var cases = parse(
            "<testcase classname=\"A\" name=\"a\"><failure>java.net.ConnectException: Connection refused\n"
                + String.format(frame, "A.a", "A", 10) + "</failure></testcase>"
            + "<testcase classname=\"B\" name=\"b\"><failure>java.net.ConnectException: Connection refused\n"
                + String.format(frame, "B.b", "B", 99) + "</failure></testcase>").getCases();
        assertThat(cases.get(0).getResult().getErrorMessage()).isEqualTo(cases.get(1).getResult().getErrorMessage());
        assertThat(cases.get(0).getResult().getStackTrace()).isNotEqualTo(cases.get(1).getResult().getStackTrace());
    }

    @Test
    public void playwright_dropsHeaderAndCodeFrame_keepsTheError() throws Exception {
        var c = parse("<testcase name=\"adds item\" classname=\"cart.spec.ts\">"
            + "<failure message=\"cart.spec.ts:12:5 adds item\" type=\"FAILURE\"><![CDATA[  1) [chromium] › cart.spec.ts:12:5 › adds item ───\n"
            + "\n"
            + "    Error: expect(locator).toBeVisible() failed\n"
            + "\n"
            + "    Locator: getByText('Added')\n"
            + "    Expected: visible\n"
            + "\n"
            + "      10 |   await page.click('#add');\n"
            + "    > 12 |   await expect(page.getByText('Added')).toBeVisible();\n"
            + "         |                                         ^\n"
            + "        at /w/tests/cart.spec.ts:12:43\n"
            + "]]></failure><system-out><![CDATA[\n[[ATTACHMENT|../test-results/cart-adds-item/test-failed-1.png]]\n]]></system-out></testcase>")
            .getCases().get(0);
        assertThat(c.getResult().getErrorMessage()).isEqualTo(
            "Error: expect(locator).toBeVisible() failed\n\nLocator: getByText('Added')\nExpected: visible");
        assertThat(c.getAttachmentPaths()).containsExactly("../test-results/cart-adds-item/test-failed-1.png");
    }

    @Test
    public void emptyBody_usesTheMessageAttribute() throws Exception {
        var r = parse("<testcase classname=\"A\" name=\"a\"><error message=\"Timeout after 30s\"/></testcase>")
            .getCases().get(0).getResult();
        assertThat(r.getStatus()).isEqualTo(TestCaseResult.TestResultStatus.BLOCKED);
        assertThat(r.getErrorMessage()).isEqualTo("Timeout after 30s");
        assertThat(r.getStackTrace()).isNull();
    }

    @Test
    public void passedTests_keepNoOutputOrAttachments() throws Exception {
        var c = parse("<testcase classname=\"A\" name=\"ok\"><system-out>[[ATTACHMENT|a.png]] lots of output</system-out></testcase>")
            .getCases().get(0);
        assertThat(c.getResult().getSystemOut()).isNull();
        assertThat(c.getAttachmentPaths()).isEmpty();
    }

    @Test
    public void longOutput_keepsTheEnd() throws Exception {
        String big = "x".repeat(70 * 1024) + "THE END";
        var r = parse("<testcase classname=\"A\" name=\"a\"><failure>boom</failure><system-out>" + big + "</system-out></testcase>")
            .getCases().get(0).getResult();
        assertThat(r.getSystemOut()).startsWith("… (").endsWith("THE END").hasSizeLessThan(66 * 1024);
    }
}
