package io.jenkins.plugins.jtm.persistence;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestCaseLocksTest {

    @Test
    public void sameTestCaseId_returnsSameMonitor() {
        assertThat(TestCaseLocks.lockFor("TC-LOCK-1")).isSameAs(TestCaseLocks.lockFor("TC-LOCK-1"));
    }

    @Test
    public void differentTestCaseIds_returnDifferentMonitors() {
        assertThat(TestCaseLocks.lockFor("TC-LOCK-2")).isNotSameAs(TestCaseLocks.lockFor("TC-LOCK-3"));
    }

    @Test
    public void nullTestCaseId_isRejected() {
        assertThatThrownBy(() -> TestCaseLocks.lockFor(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    public void concurrentCallers_shareOneMonitor() {
        Set<Object> monitors = ConcurrentHashMap.newKeySet();
        IntStream.range(0, 200).parallel().forEach(i -> monitors.add(TestCaseLocks.lockFor("TC-LOCK-PAR")));
        assertThat(monitors).hasSize(1);
    }
}
