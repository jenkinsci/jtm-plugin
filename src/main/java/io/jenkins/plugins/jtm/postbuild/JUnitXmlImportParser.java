package io.jenkins.plugins.jtm.postbuild;

import io.jenkins.plugins.jtm.core.domain.TestCaseResult;
import org.apache.commons.lang3.StringUtils;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses JUnit XML reports into {@link TestCaseResult} rows for JTM import.
 */
public final class JUnitXmlImportParser {

    private JUnitXmlImportParser() {}

    /** Test output kept per result: the end, where failures usually are. */
    static final int MAX_OUTPUT_CHARS = 64 * 1024;
    private static final int MAX_MESSAGE_CHARS = 2000;
    private static final int MAX_MESSAGE_LINES = 20;
    /** Longest {@code AUTO-} id body; longer keys are shortened to this length. */
    private static final int MAX_AUTO_ID_CHARS = 80;
    /** JUnit attachments convention, also written by Playwright's JUnit reporter. */
    private static final Pattern ATTACHMENT = Pattern.compile("\\[\\[ATTACHMENT\\|([^\\]\\r\\n]+)\\]\\]");
    /** "at com.x.Y.z(Y.java:12)", "at Object.<anonymous> (/w/x.spec.ts:3:5)". */
    private static final Pattern STACK_FRAME = Pattern.compile("^\\s+at\\s.*");
    /** Playwright code frame: "   12 |   await page…", "> 13 |   expect…", "     |     ^". */
    private static final Pattern CODE_FRAME = Pattern.compile("^\\s*>?\\s*\\d*\\s+\\|.*");
    /** Playwright header: "  1) [chromium] › cart.spec.ts:12:5 › adds item ───". */
    private static final Pattern PW_HEADER = Pattern.compile("^\\s*\\d+\\) \\[.*\\] › .*");

    public static final class ImportedCase {
        private final String caseIdentifier;
        private final String classname;
        private String displayTitle; // "name" from junit testcase (keeps spaces/umlauts)
        private final String projectScope;
        private final boolean explicitIdProvided;
        private final TestCaseResult result;
        private final List<String> attachmentPaths;

        private ImportedCase(String caseIdentifier,
                              String classname,
                              String displayTitle,
                              String projectScope,
                              boolean explicitIdProvided,
                              TestCaseResult result,
                              List<String> attachmentPaths) {
            this.caseIdentifier = caseIdentifier;
            this.classname = classname;
            this.displayTitle = displayTitle;
            this.projectScope = projectScope;
            this.explicitIdProvided = explicitIdProvided;
            this.result = result;
            this.attachmentPaths = attachmentPaths;
        }

        /** Paths named by {@code [[ATTACHMENT|…]]} lines in the test output, as written. */
        public List<String> getAttachmentPaths() { return attachmentPaths; }

        public String getCaseIdentifier() { return caseIdentifier; }
        public String getClassname() { return classname; }
        public String getDisplayTitle() { return displayTitle; }
        public String getProjectScope() { return projectScope; }
        public boolean isExplicitIdProvided() { return explicitIdProvided; }
        public TestCaseResult getResult() { return result; }
    }

    public static final class ParseResult {
        private final List<ImportedCase> cases;
        private final String projectScope;

        public ParseResult(List<ImportedCase> cases, String projectScope) {
            this.cases = new ArrayList<>(cases);
            this.projectScope = projectScope;
        }

        /**
         * Folds cases that share a test case id (e.g. parametrized tests named {@code TC-…})
         * into one, as a run holds one result per test case: the worst result is kept
         * (failed before error before passed before skipped, the first of equals), with
         * the summed duration, the attachments of all and a comment counting the statuses.
         * Call after test case ids were assigned.
         */
        public void mergeCasesWithSameTestCaseId() {
            Map<String, List<ImportedCase>> byId = new LinkedHashMap<>();
            for (ImportedCase c : cases) {
                byId.computeIfAbsent(c.getResult().getTestCaseId(), k -> new ArrayList<>()).add(c);
            }
            if (byId.size() == cases.size()) {
                return;
            }
            List<ImportedCase> merged = new ArrayList<>(byId.size());
            for (List<ImportedCase> same : byId.values()) {
                ImportedCase kept = same.get(0);
                for (ImportedCase c : same) {
                    if (rank(c.getResult().getStatus()) < rank(kept.getResult().getStatus())) {
                        kept = c;
                    }
                }
                if (same.size() > 1) {
                    long duration = 0;
                    Map<TestCaseResult.TestResultStatus, Integer> counts = new EnumMap<>(TestCaseResult.TestResultStatus.class);
                    for (ImportedCase c : same) {
                        duration += c.getResult().getDurationMs();
                        counts.merge(c.getResult().getStatus(), 1, Integer::sum);
                        if (c != kept) {
                            for (String a : c.getAttachmentPaths()) {
                                if (!kept.attachmentPaths.contains(a)) {
                                    kept.attachmentPaths.add(a);
                                }
                            }
                        }
                    }
                    kept.getResult().setDurationMs(duration);
                    List<String> parts = new ArrayList<>();
                    counts.forEach((status, n) -> parts.add(n + " " + status.name().toLowerCase(Locale.ROOT)));
                    kept.getResult().setComment(same.size() + " JUnit testcases with this id: " + String.join(", ", parts));
                }
                merged.add(kept);
            }
            cases.clear();
            cases.addAll(merged);
        }

        /**
         * Titles are the JUnit testcase names, by which cases without a {@code TC-…} name are
         * matched. Where one name occurs in several classes of the same project, those cases are
         * titled {@code classname.name} instead, so each class gets its own test case; so are
         * cases for which {@code alreadyQualified} holds (e.g. the project already has such titles),
         * so that a title does not depend on which other classes are in the import.
         * Call before matching by title; {@code projectScopeOf} gives the effective project of a case.
         */
        public void qualifyTitlesSharedByClasses(Function<ImportedCase, String> projectScopeOf,
                                                 Predicate<ImportedCase> alreadyQualified) {
            Map<String, Set<String>> classesByTitle = new HashMap<>();
            for (ImportedCase c : cases) {
                if (!c.isExplicitIdProvided()) {
                    classesByTitle.computeIfAbsent(titleKey(c, projectScopeOf), k -> new HashSet<>()).add(c.getClassname());
                }
            }
            for (ImportedCase c : cases) {
                if (!c.isExplicitIdProvided() && StringUtils.isNotEmpty(c.getClassname())
                    && (classesByTitle.get(titleKey(c, projectScopeOf)).size() > 1 || alreadyQualified.test(c))) {
                    c.displayTitle = c.getClassname() + "." + c.displayTitle;
                }
            }
        }

        private static String titleKey(ImportedCase c, Function<ImportedCase, String> projectScopeOf) {
            return StringUtils.trimToEmpty(projectScopeOf.apply(c)).toLowerCase(Locale.ROOT)
                + "::" + StringUtils.trimToEmpty(c.getDisplayTitle()).toLowerCase(Locale.ROOT);
        }

        private static int rank(TestCaseResult.TestResultStatus status) {
            switch (status) {
                case FAILED:  return 0;
                case BLOCKED: return 1;
                case PASSED:  return 2;
                case SKIPPED: return 3;
                default:      return 4;
            }
        }

        public String getProjectScope() {
            return projectScope;
        }

        public List<ImportedCase> getCases() {
            return cases;
        }

        public List<TestCaseResult> getResults() {
            List<TestCaseResult> out = new ArrayList<>(cases.size());
            for (ImportedCase c : cases) {
                out.add(c.getResult());
            }
            return out;
        }

        public Set<String> getLinkedCaseIds() {
            Set<String> linked = new LinkedHashSet<>();
            for (ImportedCase c : cases) {
                linked.add(c.getResult().getTestCaseId());
            }
            return linked;
        }
    }

    public static ParseResult parse(InputStream in) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setExpandEntityReferences(false);
        var doc = f.newDocumentBuilder().parse(in);
        var nodes = doc.getElementsByTagName("testcase");
        List<ImportedCase> cases = new ArrayList<>();
        // Fallback project scope if we cannot resolve a testsuite for a testcase.
        String fallbackProjectScope = "";
        var suites = doc.getElementsByTagName("testsuite");
        if (suites != null && suites.getLength() > 0) {
            var s0 = suites.item(0);
            if (s0 != null && s0.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE) {
                var se = (org.w3c.dom.Element) s0;
                fallbackProjectScope = StringUtils.trimToEmpty(se.getAttribute("name"));
            }
        }
        for (int i = 0; i < nodes.getLength(); i++) {
            var n = nodes.item(i);
            if (n.getNodeType() != org.w3c.dom.Node.ELEMENT_NODE) {
                continue;
            }
            var el = (org.w3c.dom.Element) n;
            String classname = StringUtils.defaultString(el.getAttribute("classname")).trim();
            String name = StringUtils.defaultString(el.getAttribute("name")).trim();
            String caseIdentifier = (StringUtils.defaultString(classname) + "#" + name).trim();
            boolean explicitId = name.matches("^TC-[A-Za-z0-9._-]+$");
            String caseId = explicitId ? name : toCaseId(classname, name);
            String projectScope = resolveNearestTestsuiteProjectScope(el).orElse(fallbackProjectScope);
            TestCaseResult.TestResultStatus status = statusFromCaseElement(el);
            long durationMs = parseDurationMs(el.getAttribute("time"));
            TestCaseResult r = new TestCaseResult(caseId, status, durationMs);
            r.setExecutedBy("postbuild");
            if (status == TestCaseResult.TestResultStatus.FAILED || status == TestCaseResult.TestResultStatus.BLOCKED) {
                var problem = (org.w3c.dom.Element) el.getElementsByTagName(
                    status == TestCaseResult.TestResultStatus.FAILED ? "failure" : "error").item(0);
                String[] split = splitFailure(problem.getAttribute("message"), problem.getTextContent());
                r.setErrorMessage(split[0]);
                r.setStackTrace(split[1]);
            } else if (status == TestCaseResult.TestResultStatus.SKIPPED) {
                r.setComment("skipped");
            }
            // Output and files only where someone will look: failures (keeps runs small)
            List<String> attachments = new ArrayList<>();
            if (r.isFailure()) {
                String out = firstChildText(el, "system-out");
                String err = firstChildText(el, "system-err");
                r.setSystemOut(tail(withoutAttachmentLines(out)));
                r.setSystemErr(tail(withoutAttachmentLines(err)));
                attachments.addAll(attachmentPaths(out));
                for (String a : attachmentPaths(err)) {
                    if (!attachments.contains(a)) {
                        attachments.add(a);
                    }
                }
            }
            cases.add(new ImportedCase(caseIdentifier, classname, name, projectScope, explicitId, r, attachments));
        }
        return new ParseResult(cases, fallbackProjectScope);
    }

    private static java.util.Optional<String> resolveNearestTestsuiteProjectScope(org.w3c.dom.Element testcaseEl) {
        org.w3c.dom.Node p = testcaseEl.getParentNode();
        while (p != null) {
            if (p.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE) {
                org.w3c.dom.Element e = (org.w3c.dom.Element) p;
                if ("testsuite".equalsIgnoreCase(e.getTagName())) {
                    return java.util.Optional.ofNullable(StringUtils.trimToNull(e.getAttribute("name")));
                }
            }
            p = p.getParentNode();
        }
        return java.util.Optional.empty();
    }

    /**
     * If the JUnit {@code name} looks like a JTM id ({@code TC-…}), use it so imports match existing cases.
     * Otherwise derive a stable {@code AUTO-…} id from classname + name.
     */
    public static String toCaseId(String classname, String name) {
        String n = StringUtils.trimToEmpty(name);
        if (n.matches("^TC-[A-Za-z0-9._-]+$")) {
            return n;
        }
        String key = (StringUtils.defaultString(classname) + "#" + n).trim();
        if (key.isEmpty()) {
            key = "unknown-testcase";
        }
        String base = key.replaceAll("[^A-Za-z0-9._-]+", "_");
        if (base.length() > MAX_AUTO_ID_CHARS) {
            // Keep the end (the method name tells cases apart) plus a hash of the full key,
            // so long classnames sharing a prefix (or a sanitized tail) do not collide.
            String hash = shortHash(key);
            base = hash + "_" + base.substring(base.length() - (MAX_AUTO_ID_CHARS - hash.length() - 1));
        }
        return "AUTO-" + base;
    }

    private static String shortHash(String s) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 5; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static TestCaseResult.TestResultStatus statusFromCaseElement(org.w3c.dom.Element el) {
        if (el.getElementsByTagName("failure").getLength() > 0) {
            return TestCaseResult.TestResultStatus.FAILED;
        }
        if (el.getElementsByTagName("error").getLength() > 0) {
            return TestCaseResult.TestResultStatus.BLOCKED;
        }
        if (el.getElementsByTagName("skipped").getLength() > 0) {
            return TestCaseResult.TestResultStatus.SKIPPED;
        }
        return TestCaseResult.TestResultStatus.PASSED;
    }

    private static long parseDurationMs(String seconds) {
        if (StringUtils.isBlank(seconds)) {
            return 0L;
        }
        try {
            return Math.max(0L, Math.round(Double.parseDouble(seconds) * 1000d));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /**
     * Error message and stack trace of a {@code <failure>} / {@code <error>}.
     * The message is the body up to the first stack or code frame (Playwright's
     * header line dropped), so results with the same cause share it – the
     * {@code message} attribute only when the body is empty (Playwright puts the
     * test location there, not the error). The stack trace is the whole body.
     *
     * @return {message, stackTrace}, each may be null
     */
    static String[] splitFailure(String messageAttr, String body) {
        String text = body == null ? "" : body.replace("\r\n", "\n").strip();
        if (text.isEmpty()) {
            return new String[] {StringUtils.trimToNull(messageAttr), null};
        }
        List<String> lines = new ArrayList<>();
        int chars = 0;
        for (String line : text.split("\n")) {
            if (lines.isEmpty() && (line.isBlank() || PW_HEADER.matcher(line).matches())) {
                continue;
            }
            if (STACK_FRAME.matcher(line).matches() || CODE_FRAME.matcher(line).matches()
                || lines.size() >= MAX_MESSAGE_LINES || chars >= MAX_MESSAGE_CHARS) {
                break;
            }
            lines.add(line.strip());
            chars += line.length();
        }
        String message = StringUtils.trimToNull(String.join("\n", lines).replaceAll("\n{3,}", "\n\n"));
        if (message == null) {
            message = StringUtils.trimToNull(messageAttr);
        } else if (message.length() > MAX_MESSAGE_CHARS) {
            message = message.substring(0, MAX_MESSAGE_CHARS - 1) + "…";
        }
        String stack = text.equals(message) ? null : text;
        return new String[] {message, stack};
    }

    /** The end of a long output, marked as cut. */
    static String tail(String output) {
        if (output == null || output.length() <= MAX_OUTPUT_CHARS) {
            return output;
        }
        int cut = output.length() - MAX_OUTPUT_CHARS;
        return "… (" + cut + " characters cut)\n" + output.substring(cut);
    }

    /** The output without {@code [[ATTACHMENT|…]]} lines (the files are shown as attachments); null if nothing is left. */
    static String withoutAttachmentLines(String output) {
        if (output == null) {
            return null;
        }
        return StringUtils.trimToNull(output.replaceAll("(?m)^[ \\t]*\\[\\[ATTACHMENT\\|[^\\]\\r\\n]+\\]\\][ \\t]*(\\r?\\n|$)", ""));
    }

    static List<String> attachmentPaths(String output) {
        List<String> paths = new ArrayList<>();
        if (output == null) {
            return paths;
        }
        Matcher m = ATTACHMENT.matcher(output);
        while (m.find()) {
            String p = m.group(1).trim();
            if (!p.isEmpty() && !paths.contains(p)) {
                paths.add(p);
            }
        }
        return paths;
    }

    private static String firstChildText(org.w3c.dom.Element el, String tag) {
        var list = el.getElementsByTagName(tag);
        if (list.getLength() == 0) {
            return null;
        }
        return StringUtils.trimToNull(list.item(0).getTextContent());
    }
}
