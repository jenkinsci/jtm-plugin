package io.jenkins.plugins.jtm.ui.actions;

import hudson.model.User;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.Stapler;
import org.kohsuke.stapler.StaplerRequest2;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads optional {@code ?project=} query parameter for scoping test cases and runs in the UI.
 * When the request has no {@code project} parameter, falls back to the signed-in user’s
 * saved preference ({@link JtmUserPreferredProjectProperty}).
 *
 * <p>Also supports {@code ?jtmAllProjects=1}: clears the saved preference and returns “all projects”.
 * Some proxies strip empty {@code ?project=}, so this explicit flag is reliable for automation.
 */
public final class JtmProjectFilter {

    private static final Logger LOG = Logger.getLogger(JtmProjectFilter.class.getName());

    private JtmProjectFilter() {}

    /**
     * Clears the signed-in user’s saved project scope without using a query string (for automation
     * when {@code ?project=} / {@code ?jtmAllProjects=} is unreliable behind proxies).
     */
    public static void clearPreferredProjectForCurrentUser() {
        savePreferredProject(null);
    }

    /** Trimmed project key, or {@code null} when “all projects”. */
    public static String current() {
        StaplerRequest2 req = Stapler.getCurrentRequest2();
        if (req == null) {
            return preferredProjectFromUser();
        }
        if ("1".equals(StringUtils.trimToEmpty(req.getParameter("jtmAllProjects")))) {
            savePreferredProject(null);
            return null;
        }
        if (req.getParameterMap().containsKey("project")) {
            String p = StringUtils.trimToNull(req.getParameter("project"));
            savePreferredProject(p);
            return p;
        }
        return preferredProjectFromUser();
    }

    private static String preferredProjectFromUser() {
        User u = User.current();
        if (u == null) {
            return null;
        }
        JtmUserPreferredProjectProperty prop = u.getProperty(JtmUserPreferredProjectProperty.class);
        if (prop == null || StringUtils.isBlank(prop.getPreferredProjectScope())) {
            return null;
        }
        return prop.getPreferredProjectScope();
    }

    private static void savePreferredProject(String trimmedOrNull) {
        User u = User.current();
        if (u == null) {
            return;
        }
        try {
            JtmUserPreferredProjectProperty prop = u.getProperty(JtmUserPreferredProjectProperty.class);
            String stored = prop == null ? null : prop.getPreferredProjectScope();
            if (Objects.equals(stored, StringUtils.trimToNull(trimmedOrNull))) {
                // unchanged: current() runs many times per page, so avoid rewriting config.xml
                return;
            }
            if (prop == null) {
                // addProperty persists the user
                u.addProperty(new JtmUserPreferredProjectProperty(trimmedOrNull));
                return;
            }
            prop.setPreferredProjectScope(trimmedOrNull);
            u.save();
        } catch (IOException e) {
            LOG.log(Level.FINE, "[JTM] Could not persist preferred project for user", e);
        } catch (RuntimeException e) {
            // User.save / addProperty can throw (e.g. ACL, disk); do not break page render for filter reads.
            LOG.log(Level.WARNING, "[JTM] Could not persist preferred project for user", e);
        }
    }

    /** Suffix like {@code ?project=foo} or empty string. */
    public static String urlQueryParam() {
        String p = current();
        if (p == null) {
            return "";
        }
        try {
            return "?project=" + URLEncoder.encode(p, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            return "?project=" + p;
        }
    }
}
