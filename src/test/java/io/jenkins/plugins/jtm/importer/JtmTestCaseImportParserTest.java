package io.jenkins.plugins.jtm.importer;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class JtmTestCaseImportParserTest {

    @Test
    public void parsesMinimalBundle() throws Exception {
        String json = "{ \"version\": 1, \"testCases\": [ { \"title\": \"Hello\", \"steps\": [ { \"action\": \"A1\", \"expectedResult\": \"E1\" } ] } ] }";
        JtmTestCaseImportParser.ImportBundle b = JtmTestCaseImportParser.parse(json);
        assertThat(b.testCases).hasSize(1);
        assertThat(b.testCases.get(0).title).isEqualTo("Hello");
        assertThat(b.testCases.get(0).steps).hasSize(1);
        assertThat(b.testCases.get(0).steps.get(0).action).isEqualTo("A1");
    }

    @Test
    public void mapsProjectKeyAndIgnoresUnknownProperties() throws Exception {
        String json = "{ \"version\": 2, \"extra\": true, \"testCases\": [ { \"id\": \"TC-1\", \"title\": \"T\","
            + " \"projectKey\": \"Demo\", \"tags\": [\"a\", \"b\"], \"priority\": \"HIGH\", \"unknown\": 1 } ] }";
        JtmTestCaseImportParser.ImportBundle b = JtmTestCaseImportParser.parse(json);
        assertThat(b.version).isEqualTo(2);
        JtmTestCaseImportParser.ImportCaseDto dto = b.testCases.get(0);
        assertThat(dto.id).isEqualTo("TC-1");
        assertThat(dto.projectScope).isEqualTo("Demo");
        assertThat(dto.tags).containsExactly("a", "b");
        assertThat(dto.priority).isEqualTo("HIGH");
        assertThat(dto.steps).isEmpty();
    }

    @Test
    public void missingTestCases_defaultsToEmptyList() throws Exception {
        assertThat(JtmTestCaseImportParser.parse("{ \"version\": 1 }").testCases).isEmpty();
    }

    @Test
    public void parseBytesAndStream_decodeUtf8() throws Exception {
        String json = "{ \"testCases\": [ { \"title\": \"Größe prüfen\" } ] }";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        assertThat(JtmTestCaseImportParser.parseBytes(bytes).testCases.get(0).title).isEqualTo("Größe prüfen");
        assertThat(JtmTestCaseImportParser.parse(new ByteArrayInputStream(bytes)).testCases.get(0).title)
            .isEqualTo("Größe prüfen");
    }

    @Test
    public void invalidJson_throwsIOException() {
        assertThatThrownBy(() -> JtmTestCaseImportParser.parse("{ not json"))
            .isInstanceOf(IOException.class);
    }
}
