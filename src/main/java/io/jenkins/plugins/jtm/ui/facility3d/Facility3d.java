package io.jenkins.plugins.jtm.ui.facility3d;

import io.jenkins.plugins.jtm.security.JtmPermissions;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Serves the 3D test facility (experimental): the Vite build of
 * {@code prototypes/3d-facility}, put on the classpath by the Maven build
 * ({@code npm run build:plugin}).
 * <ul>
 *   <li>{@code /jtm/3d/} – run archive; {@code /jtm/3d/assets/*} – hashed, immutable files</li>
 *   <li>{@code /jtm/runs/{id}/3d/} – the same page, started in that run</li>
 * </ul>
 * The page gets {@code <base href>} pointing at {@code /jtm/3d/} plus its settings
 * as meta tags (no inline script). 404 while the switch in
 * {@link JtmExperimentalConfiguration} is off.
 */
public final class Facility3d {

    static final String RESOURCES = "/io/jenkins/plugins/jtm/ui/facility3d/app/";
    private static final Pattern ASSET = Pattern.compile("/assets/[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*\\.(js|css|svg|png|woff2)");

    private Facility3d() {}

    public static boolean isEnabled() {
        JtmExperimentalConfiguration c = JtmExperimentalConfiguration.get();
        return c != null && c.isFacility3d();
    }

    /** {@code /jtm/3d/…}: the page (rest "" or "/") or one of its assets. */
    public static void serve(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException {
        String rest = StringUtils.defaultString(req.getRestOfPath());
        if (rest.startsWith("/assets/")) {
            serveAsset(rest, rsp);
        } else {
            servePage(req, rsp, null);
        }
    }

    /** The page, started in {@code runId} (null: run archive). */
    public static void servePage(StaplerRequest2 req, StaplerResponse2 rsp, String runId) throws IOException {
        requireEnabled();
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        String rest = StringUtils.defaultString(req.getRestOfPath());
        if (!rest.isEmpty() && !rest.equals("/")) {
            throw HttpResponses.notFound();
        }
        if (!req.getRequestURI().endsWith("/")) {
            // relative asset paths need the trailing slash
            rsp.sendRedirect2(req.getRequestURI() + "/");
            return;
        }
        String html = read("index.html");
        if (html == null) {
            throw HttpResponses.error(404, "3D facility not built into this plugin (built with -Djtm3d.skip?)");
        }
        String jtm = req.getContextPath() + "/jtm";
        StringBuilder head = new StringBuilder("<head>\n    <base href=\"").append(attr(jtm + "/3d/")).append("\">\n")
                .append("    <meta name=\"jtm-base\" content=\"").append(attr(jtm)).append("\">\n");
        if (runId != null) {
            head.append("    <meta name=\"jtm-run\" content=\"").append(attr(runId)).append("\">\n");
        }
        byte[] body = html.replaceFirst("<head>\\s*", java.util.regex.Matcher.quoteReplacement(head.toString() + "    "))
                .getBytes(StandardCharsets.UTF_8);
        rsp.setStatus(200);
        rsp.setContentType("text/html;charset=UTF-8");
        rsp.setHeader("Cache-Control", "no-store");
        rsp.getOutputStream().write(body);
    }

    private static void serveAsset(String rest, StaplerResponse2 rsp) throws IOException {
        requireEnabled();
        JtmPermissions.checkPermission(JtmPermissions.TEST_VIEW);
        if (!ASSET.matcher(rest).matches()) {
            throw HttpResponses.notFound();
        }
        try (InputStream in = Facility3d.class.getResourceAsStream(RESOURCES + rest.substring(1))) {
            if (in == null) {
                throw HttpResponses.notFound();
            }
            byte[] bytes = in.readAllBytes();
            rsp.setStatus(200);
            rsp.setContentType(contentType(rest));
            // file names carry a content hash
            rsp.setHeader("Cache-Control", "private, max-age=31536000, immutable");
            rsp.setContentLength(bytes.length);
            rsp.getOutputStream().write(bytes);
        }
    }

    private static void requireEnabled() {
        if (!isEnabled()) {
            throw HttpResponses.notFound();
        }
    }

    private static String read(String name) throws IOException {
        try (InputStream in = Facility3d.class.getResourceAsStream(RESOURCES + name)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String contentType(String path) {
        String ext = path.substring(path.lastIndexOf('.') + 1);
        switch (ext) {
            case "js": return "text/javascript;charset=UTF-8";
            case "css": return "text/css;charset=UTF-8";
            case "svg": return "image/svg+xml";
            case "png": return "image/png";
            case "woff2": return "font/woff2";
            default: return "application/octet-stream";
        }
    }

    private static String attr(String s) {
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
