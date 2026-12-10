package io.jenkins.plugins.jtm.ui.actions;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Links written into a failure analysis note (ticket, chat thread, build), shown
 * as clickable chips next to the note. Only http(s) URLs. Same rules as
 * {@code noteLinks} in run-detail.js and in the 3D facility.
 */
public final class NoteLinks {

    /** At most this many chips per note. */
    static final int MAX_LINKS = 5;
    private static final int MAX_LABEL = 40;

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"'`]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING = Pattern.compile("[.,;:!?]+$");
    private static final Pattern TICKET_KEY = Pattern.compile("[A-Z][A-Z0-9_]+-\\d+");
    private static final Pattern ISSUE = Pattern.compile("/(?:issues|pull|pulls|merge_requests)/(\\d+)(?:/|$)");

    private NoteLinks() {}

    /** A link of a note: full URL and a short label. */
    public static final class Link {
        private final String url;
        private final String label;

        Link(String url, String label) {
            this.url = url;
            this.label = label;
        }

        public String getUrl() { return url; }
        public String getLabel() { return label; }
    }

    public static List<Link> of(String note) {
        List<Link> out = new ArrayList<>();
        if (note == null || note.isEmpty()) {
            return out;
        }
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = URL.matcher(note);
        while (m.find() && out.size() < MAX_LINKS) {
            String url = trim(m.group());
            URI uri;
            try {
                // URI is stricter than browsers: encode what it rejects, keep the URL as written
                uri = new URI(url.replace("|", "%7C").replace("{", "%7B").replace("}", "%7D")
                    .replace("^", "%5E").replace("\\", "%5C"));
            } catch (URISyntaxException e) {
                continue;
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (uri.getHost() == null || !(scheme.equals("http") || scheme.equals("https")) || !seen.add(url)) {
                continue;
            }
            out.add(new Link(url, label(uri)));
        }
        return out;
    }

    /** Drops punctuation that ends the sentence and unbalanced closing brackets. */
    static String trim(String url) {
        String u = url;
        while (true) {
            String before = u;
            u = TRAILING.matcher(u).replaceAll("");
            if (u.endsWith(")") && count(u, '(') < count(u, ')')) {
                u = u.substring(0, u.length() - 1);
            }
            if (u.endsWith("]") && count(u, '[') < count(u, ']')) {
                u = u.substring(0, u.length() - 1);
            }
            if (u.equals(before)) {
                return u;
            }
        }
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) n++;
        }
        return n;
    }

    /** "PAY-123" for a ticket, "#91" for an issue / pull or merge request, else host and last segment. */
    static String label(URI uri) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        List<String> segments = new ArrayList<>();
        for (String p : path.split("/")) {
            if (!p.isEmpty()) {
                segments.add(p);
            }
        }
        String last = segments.isEmpty() ? "" : segments.get(segments.size() - 1);
        if (TICKET_KEY.matcher(last).matches()) {
            return last;
        }
        String query = uri.getQuery() == null ? "" : uri.getQuery();
        Matcher key = Pattern.compile("(?:^|&)selectedIssue=([A-Z][A-Z0-9_]+-\\d+)").matcher(query);
        if (key.find()) {
            return key.group(1);
        }
        Matcher issue = ISSUE.matcher(path);
        if (issue.find()) {
            return "#" + issue.group(1);
        }
        String host = uri.getHost().replaceFirst("^www\\.", "");
        String label = segments.isEmpty() ? host : host + (segments.size() == 1 ? "/" : "/…/") + last;
        return label.length() > MAX_LABEL ? label.substring(0, MAX_LABEL - 1) + "…" : label;
    }
}
