package io.jenkins.plugins.jtm.ui.actions;

import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import io.jenkins.plugins.jtm.core.domain.TestCaseResult.TriageState;
import io.jenkins.plugins.jtm.core.domain.TestRun;
import io.jenkins.plugins.jtm.core.service.SameError;
import io.jenkins.plugins.jtm.persistence.JtmStore;
import org.apache.commons.lang3.StringUtils;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Markdown report of the failure analysis of one run, grouped by error so a
 * ticket or chat post lists each cause once – the same text as "Copy triage
 * report" in the 3D facility. Open groups first, then larger groups.
 */
final class TriageReport {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private TriageReport() {}

    static String markdown(TestRun run, JtmStore store, Instant now) {
        List<TestCaseResult> results = run.getResults();
        Map<String, List<TestCaseResult>> groups = SameError.groups(results);
        long failures = groups.values().stream().mapToLong(List::size).sum();
        long done = groups.values().stream().flatMap(List::stream).filter(r -> !isOpen(r)).count();
        Map<String, String> suiteOf = RunJson.suiteNames(store);

        StringBuilder md = new StringBuilder();
        md.append("## Triage #").append(run.getBuildNumber()).append(' ').append(StringUtils.defaultIfBlank(run.getJobName(), "—")).append("\n\n");
        md.append(failures).append(" failures · ").append(groups.size()).append(" distinct errors · ")
            .append(done).append('/').append(failures).append(" triaged\n");
        md.append("Run: ").append(StringUtils.defaultIfBlank(run.getName(), run.getId()));
        if (StringUtils.isNotBlank(run.getBranch())) {
            md.append(" · ").append(run.getBranch());
        }
        if (StringUtils.isNotBlank(run.getEnvironment())) {
            md.append(" · ").append(run.getEnvironment());
        }
        md.append(" · ").append(STAMP.format(now)).append(" UTC\n");

        List<List<TestCaseResult>> ordered = new ArrayList<>(groups.values());
        ordered.sort(Comparator.<List<TestCaseResult>>comparingLong(g -> g.stream().filter(TriageReport::isOpen).count())
            .reversed().thenComparing(Comparator.<List<TestCaseResult>>comparingInt(List::size).reversed()));
        for (List<TestCaseResult> g : ordered) {
            TestCaseResult first = g.get(0);
            String err = first.getErrorMessage() == null ? "(no error message)"
                : Arrays.stream(first.getErrorMessage().split("\n")).map(String::trim).filter(l -> !l.isEmpty())
                    .collect(Collectors.joining(" / "));
            md.append("\n### ").append(g.size() > 1 ? g.size() + "× " : "").append(oneLine(err, 140)).append('\n');
            for (TestCaseResult r : g) {
                String[] label = RunJson.label(r.getTestCaseId(), store, suiteOf);
                TriageState st = r.getTriageStateOrDefault();
                md.append("- [").append(st == TriageState.NOT_INVESTIGATED ? ' ' : 'x').append("] **")
                    .append(r.getTestCaseId()).append("** ").append(label[0]).append(" (").append(label[1]).append(") · ")
                    .append(stateLabel(st));
                if (StringUtils.isNotBlank(r.getTriageNote())) {
                    md.append(" – ").append(oneLine(r.getTriageNote(), 400));
                }
                md.append('\n');
            }
        }
        return md.toString();
    }

    private static boolean isOpen(TestCaseResult r) {
        return r.getTriageStateOrDefault() == TriageState.NOT_INVESTIGATED;
    }

    private static String stateLabel(TriageState st) {
        switch (st) {
            case INVESTIGATED: return "investigated";
            default: return "open";
        }
    }

    private static String oneLine(String s, int max) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > max ? t.substring(0, max - 1) + "…" : t;
    }
}
