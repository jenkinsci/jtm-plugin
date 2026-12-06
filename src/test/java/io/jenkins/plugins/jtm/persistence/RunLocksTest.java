package io.jenkins.plugins.jtm.persistence;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class RunLocksTest {

    @Test
    public void sameRunId_returnsSameMonitor() {
        assertThat(RunLocks.lockFor("RUN-LOCK-1")).isSameAs(RunLocks.lockFor("RUN-LOCK-1"));
    }

    @Test
    public void differentRunIds_returnDifferentMonitors() {
        assertThat(RunLocks.lockFor("RUN-LOCK-2")).isNotSameAs(RunLocks.lockFor("RUN-LOCK-3"));
    }

    @Test
    public void nullRunId_isRejected() {
        assertThatThrownBy(() -> RunLocks.lockFor(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    public void concurrentCallers_shareOneMonitor() {
        Set<Object> monitors = ConcurrentHashMap.newKeySet();
        IntStream.range(0, 200).parallel().forEach(i -> monitors.add(RunLocks.lockFor("RUN-LOCK-PAR")));
        assertThat(monitors).hasSize(1);
    }
}
