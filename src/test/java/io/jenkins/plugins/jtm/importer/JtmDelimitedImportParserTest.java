package io.jenkins.plugins.jtm.importer;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class JtmDelimitedImportParserTest {

    @Test
    public void parsesCsvRowsWithSteps() {
        String csv = "id,title,description,type,priority,risk,lifecycleStatus,projectKey,tags,steps\n"
            + "TC-CSV-1,Case 1,Desc,MANUAL,HIGH,MEDIUM,READY,Demo,\"a;b\","
            + "\"Open=>Visible|Submit=>Saved\"";
        JtmTestCaseImportParser.ImportBundle b = JtmDelimitedImportParser.parseCsv(csv);
        assertThat(b.testCases).hasSize(1);
        assertThat(b.testCases.get(0).id).isEqualTo("TC-CSV-1");
        assertThat(b.testCases.get(0).steps).hasSize(2);
        assertThat(b.testCases.get(0).steps.get(1).expectedResult).isEqualTo("Saved");
    }

    @Test
    public void nullOrBlankContent_yieldsEmptyBundle() {
        assertThat(JtmDelimitedImportParser.parseCsv(null).testCases).isEmpty();
        assertThat(JtmDelimitedImportParser.parseCsv("   ").testCases).isEmpty();
        assertThat(JtmDelimitedImportParser.parseCsv(null).version).isEqualTo(1);
    }

    @Test
    public void headerOnly_yieldsNoCases() {
        assertThat(JtmDelimitedImportParser.parseCsv("id,title\n").testCases).isEmpty();
    }

    @Test
    public void mapsAllColumnsAndTrimsValues() {
        String csv = "id,title,description,type,priority,risk,lifecycleStatus,projectKey,tags,steps\n"
            + " TC-1 , Title ,  Desc , AUTOMATED , LOW , HIGH , READY , Demo , \"smoke, ui;  ;regression\" ,\n";
        JtmTestCaseImportParser.ImportCaseDto dto = JtmDelimitedImportParser.parseCsv(csv).testCases.get(0);
        assertThat(dto.id).isEqualTo("TC-1");
        assertThat(dto.title).isEqualTo("Title");
        assertThat(dto.description).isEqualTo("Desc");
        assertThat(dto.type).isEqualTo("AUTOMATED");
        assertThat(dto.priority).isEqualTo("LOW");
        assertThat(dto.risk).isEqualTo("HIGH");
        assertThat(dto.lifecycleStatus).isEqualTo("READY");
        assertThat(dto.projectScope).isEqualTo("Demo");
        assertThat(dto.tags).containsExactly("smoke", "ui", "regression");
        assertThat(dto.steps).isEmpty();
    }

    @Test
    public void headerLookupIsCaseInsensitiveAndOrderIndependent() {
        String csv = "TITLE,Id\nHello,TC-9";
        JtmTestCaseImportParser.ImportCaseDto dto = JtmDelimitedImportParser.parseCsv(csv).testCases.get(0);
        assertThat(dto.id).isEqualTo("TC-9");
        assertThat(dto.title).isEqualTo("Hello");
        assertThat(dto.description).isNull();
        assertThat(dto.tags).isEmpty();
        assertThat(dto.steps).isEmpty();
    }

    @Test
    public void headerNamesAreTrimmed() {
        String csv = "﻿id, title , description\nTC-1, Hello , World";
        JtmTestCaseImportParser.ImportCaseDto dto = JtmDelimitedImportParser.parseCsv(csv).testCases.get(0);
        assertThat(dto.id).isEqualTo("TC-1");
        assertThat(dto.title).isEqualTo("Hello");
        assertThat(dto.description).isEqualTo("World");
    }

    @Test
    public void missingTrailingColumns_areNull() {
        String csv = "id,title,description\nTC-1,Only title";
        JtmTestCaseImportParser.ImportCaseDto dto = JtmDelimitedImportParser.parseCsv(csv).testCases.get(0);
        assertThat(dto.title).isEqualTo("Only title");
        assertThat(dto.description).isNull();
    }

    @Test
    public void handlesWindowsAndOldMacLineEndingsAndSkipsBlankLines() {
        String csv = "id,title\r\nTC-1,A\r\n\r\nTC-2,B\rTC-3,C\n   \n";
        assertThat(JtmDelimitedImportParser.parseCsv(csv).testCases)
            .extracting(c -> c.id)
            .containsExactly("TC-1", "TC-2", "TC-3");
    }

    @Test
    public void quotedFieldsMayContainCommas() {
        String csv = "id,title,description\nTC-1,\"Login, logout\",\"a,b,c\"";
        JtmTestCaseImportParser.ImportCaseDto dto = JtmDelimitedImportParser.parseCsv(csv).testCases.get(0);
        assertThat(dto.title).isEqualTo("Login, logout");
        assertThat(dto.description).isEqualTo("a,b,c");
    }

    @Test
    public void stepsWithoutExpectedResultAndEmptyEntries() {
        String csv = "id,steps\nTC-1,\" Open | | Check => ok => really |Close=> \"";
        JtmTestCaseImportParser.ImportCaseDto dto = JtmDelimitedImportParser.parseCsv(csv).testCases.get(0);
        assertThat(dto.steps).extracting(s -> s.action).containsExactly("Open", "Check", "Close");
        assertThat(dto.steps).extracting(s -> s.expectedResult).containsExactly("", "ok => really", "");
    }
}
