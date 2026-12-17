package io.jenkins.plugins.jtm;

import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.postbuild.JUnitXmlImportParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class JUnitXmlImportParserTest {

    @Test
    public void parse_sampleFixture_mapsTcIdsAndStatuses() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/fixtures/sample-junit-jtm.xml")) {
            assertThat(in).isNotNull();
            JUnitXmlImportParser.ParseResult pr = JUnitXmlImportParser.parse(in);
            assertThat(pr.getProjectScope()).isEqualTo("jtm-sample");
            List<TestCaseResult> results = pr.getResults();
            assertThat(results).hasSize(2);
            assertThat(results.get(0).getTestCaseId()).isEqualTo("TC-JUNIT-IMPORT-1");
            assertThat(results.get(0).getStatus()).isEqualTo(TestCaseResult.TestResultStatus.PASSED);
            assertThat(results.get(1).getTestCaseId()).isEqualTo("TC-JUNIT-IMPORT-2");
            assertThat(results.get(1).getStatus()).isEqualTo(TestCaseResult.TestResultStatus.FAILED);
            assertThat(pr.getLinkedCaseIds()).containsExactly("TC-JUNIT-IMPORT-1", "TC-JUNIT-IMPORT-2");
        }
    }

    @Test
    public void qualifyTitlesSharedByClasses_prefixesClassOnlyWhereNameIsAmbiguous() throws Exception {
        String xml = "<testsuites>"
            + "<testsuite name=\"A\"><testcase classname=\"shop.CartIT\" name=\"addsItem\"/>"
            + "<testcase classname=\"shop.CartIT\" name=\"removesItem\"/>"
            + "<testcase classname=\"shop.CartIT\" name=\"TC-7\"/></testsuite>"
            + "<testsuite name=\"B\"><testcase classname=\"shop.WishlistIT\" name=\"AddsItem\"/>"
            + "<testcase classname=\"shop.WishlistIT\" name=\"TC-7\"/></testsuite>"
            + "</testsuites>";
        JUnitXmlImportParser.ParseResult pr = JUnitXmlImportParser.parse(
            new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        pr.qualifyTitlesSharedByClasses(c -> "Webshop", c -> false);

        assertThat(pr.getCases()).extracting(JUnitXmlImportParser.ImportedCase::getDisplayTitle)
            .containsExactly("shop.CartIT.addsItem", "removesItem", "TC-7", "shop.WishlistIT.AddsItem", "TC-7");
    }

    @Test
    public void qualifyTitlesSharedByClasses_keepsSameNameInDifferentProjects() throws Exception {
        String xml = "<testsuites>"
            + "<testsuite name=\"A\"><testcase classname=\"shop.CartIT\" name=\"addsItem\"/></testsuite>"
            + "<testsuite name=\"B\"><testcase classname=\"shop.WishlistIT\" name=\"addsItem\"/></testsuite>"
            + "</testsuites>";
        JUnitXmlImportParser.ParseResult pr = JUnitXmlImportParser.parse(
            new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        pr.qualifyTitlesSharedByClasses(JUnitXmlImportParser.ImportedCase::getProjectScope, c -> false);

        assertThat(pr.getCases()).extracting(JUnitXmlImportParser.ImportedCase::getDisplayTitle)
            .containsExactly("addsItem", "addsItem");
    }

    @Test
    public void qualifyTitlesSharedByClasses_qualifiesUniqueNameWhenAlreadyQualified() throws Exception {
        String xml = "<testsuite name=\"A\"><testcase classname=\"shop.WishlistIT\" name=\"addsItem\"/>"
            + "<testcase classname=\"shop.WishlistIT\" name=\"removesItem\"/></testsuite>";
        JUnitXmlImportParser.ParseResult pr = JUnitXmlImportParser.parse(
            new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        pr.qualifyTitlesSharedByClasses(c -> "Webshop", c -> "addsItem".equals(c.getDisplayTitle()));

        assertThat(pr.getCases()).extracting(JUnitXmlImportParser.ImportedCase::getDisplayTitle)
            .containsExactly("shop.WishlistIT.addsItem", "removesItem");
    }

    @Test
    public void toCaseId_prefersJtmStyleIdInName() {
        assertThat(JUnitXmlImportParser.toCaseId("any.Class", "TC-ABC-1")).isEqualTo("TC-ABC-1");
    }

    @Test
    public void toCaseId_generatesAutoWhenNotTcPrefixed() {
        assertThat(JUnitXmlImportParser.toCaseId("pkg.Foo", "testMethod"))
            .startsWith("AUTO-");
    }

    @Test
    public void toCaseId_keepsShortIdsUnchanged() {
        assertThat(JUnitXmlImportParser.toCaseId("pkg.Foo", "test Method"))
            .isEqualTo("AUTO-pkg.Foo_test_Method");
    }

    @Test
    public void toCaseId_longClassnamesStayDistinctAndBounded() {
        String cls = "com.example.shop.backend.payment.integration.PaymentServiceIntegrationTest";
        String a = JUnitXmlImportParser.toCaseId(cls, "refundIsRejectedWhenAmountExceedsCapture");
        String b = JUnitXmlImportParser.toCaseId(cls, "refundIsAcceptedWhenAmountMatchesCapture");
        assertThat(a).isNotEqualTo(b);
        assertThat(a).hasSize("AUTO-".length() + 80).endsWith("refundIsRejectedWhenAmountExceedsCapture");
        assertThat(JUnitXmlImportParser.toCaseId(cls, "refundIsRejectedWhenAmountExceedsCapture")).isEqualTo(a);
        // Same sanitized tail, different full key
        assertThat(JUnitXmlImportParser.toCaseId("a." + cls, "x y"))
            .isNotEqualTo(JUnitXmlImportParser.toCaseId("b." + cls, "x y"));
    }
}
