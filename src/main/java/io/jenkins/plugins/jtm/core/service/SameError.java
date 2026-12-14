package io.jenkins.plugins.jtm.core.service;

import io.jenkins.plugins.jtm.core.domain.TestCaseResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * "Same error" groups of the failures of one run – the same rule as the 3D
 * facility ({@code data/analysis.ts}): the error message with whitespace
 * normalised. Deliberately strict (no masking of numbers: {@code <500>} and
 * {@code <503>} are different causes); failures without a message never group.
 */
public final class SameError {

    private SameError() {}

    /** Grouping key of a failure, or null if it has no error message. */
    public static String signature(TestCaseResult r) {
        String msg = r.getErrorMessage();
        if (msg == null) {
            return null;
        }
        String sig = msg.replaceAll("\\s+", " ").trim();
        return sig.isEmpty() ? null : sig;
    }

    /** Failures grouped by signature, in result order; key {@code #id} for a failure without message. */
    public static Map<String, List<TestCaseResult>> groups(List<TestCaseResult> results) {
        Map<String, List<TestCaseResult>> bySig = new LinkedHashMap<>();
        for (TestCaseResult r : results) {
            if (!r.isFailure() || r.getTestCaseId() == null) {
                continue;
            }
            String sig = signature(r);
            bySig.computeIfAbsent(sig != null ? sig : "#" + r.getTestCaseId(), k -> new ArrayList<>()).add(r);
        }
        return bySig;
    }

    /** testCaseId → ids of all failures with the same error (incl. itself), only for groups of 2+. */
    public static Map<String, List<String>> clusters(List<TestCaseResult> results) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<TestCaseResult>> g : groups(results).entrySet()) {
            if (g.getKey().startsWith("#") || g.getValue().size() < 2) {
                continue;
            }
            List<String> ids = new ArrayList<>();
            for (TestCaseResult r : g.getValue()) {
                ids.add(r.getTestCaseId());
            }
            List<String> view = Collections.unmodifiableList(ids);
            for (String id : ids) {
                out.put(id, view);
            }
        }
        return out;
    }

    /** Causes to look at: a group counts once, a failure without message on its own. */
    public static int distinctErrors(List<TestCaseResult> results) {
        return groups(results).size();
    }

    /** Ids of all failures with the same error as {@code source}, always including the source itself. */
    static Set<String> idsLike(List<TestCaseResult> results, TestCaseResult source) {
        Set<String> ids = new HashSet<>();
        ids.add(source.getTestCaseId());
        String sig = signature(source);
        if (sig == null) {
            return ids;
        }
        for (TestCaseResult r : results) {
            if (r.isFailure() && sig.equals(signature(r))) {
                ids.add(r.getTestCaseId());
            }
        }
        return ids;
    }
}
