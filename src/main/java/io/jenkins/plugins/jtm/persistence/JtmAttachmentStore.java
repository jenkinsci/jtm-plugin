package io.jenkins.plugins.jtm.persistence;

import io.jenkins.plugins.jtm.core.domain.ResultAttachment;
import jenkins.model.Jenkins;
import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Files of results (screenshots, logs) under
 * {@code $JENKINS_HOME/jtm/attachments/<runId>/<testCaseId>/<file>}.
 * Only images and plain-text logs; names are generated, never taken as paths.
 */
public final class JtmAttachmentStore {

    private static final Logger LOG = Logger.getLogger(JtmAttachmentStore.class.getName());

    /** Larger files are skipped by the import. */
    public static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    public static final int MAX_FILES_PER_RESULT = 10;
    /** Per import, so one broken job cannot fill the controller's disk. */
    public static final long MAX_BYTES_PER_IMPORT = 100L * 1024 * 1024;

    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9._-]{1,120}");

    private JtmAttachmentStore() {}

    public static File root() {
        return new File(new File(Jenkins.get().getRootDir(), "jtm"), "attachments");
    }

    /** Kind by file extension; null = not kept. */
    public static ResultAttachment.Kind kindOf(String fileName) {
        String n = fileName.toLowerCase(Locale.ROOT);
        if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".gif") || n.endsWith(".webp")) {
            return ResultAttachment.Kind.IMAGE;
        }
        if (n.endsWith(".txt") || n.endsWith(".log")) {
            return ResultAttachment.Kind.LOG;
        }
        return null;
    }

    public static String contentType(String file) {
        String n = file.toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        return "text/plain;charset=UTF-8";
    }

    /** "3-test-failed-1.png" for the 4th attachment named "test failed 1.png". */
    public static String storedName(int index, String originalName) {
        String base = originalName.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^[._]+", "");
        if (base.length() > 100) {
            base = base.substring(base.length() - 100);
        }
        return index + "-" + (base.isEmpty() ? "file" : base);
    }

    /** Folder of one result; created on demand by the caller. */
    public static File resultDir(String runId, String testCaseId) {
        return new File(new File(root(), segment(runId)), segment(testCaseId));
    }

    /** An existing stored file, or null (also for any name that is not a plain file name). */
    public static File find(String runId, String testCaseId, String file) {
        if (!isSafe(runId) || !isSafe(testCaseId) || !isSafe(file) || file.startsWith(".")) {
            return null;
        }
        File f = new File(resultDir(runId, testCaseId), file);
        return f.isFile() ? f : null;
    }

    /** Whether files of this result can be stored (ids usable as folder names). */
    public static boolean canStore(String runId, String testCaseId) {
        return isSafe(runId) && !runId.startsWith(".") && isSafe(testCaseId) && !testCaseId.startsWith(".");
    }

    /** Removes the files of one result (before a re-import stores new ones). */
    public static void clearResult(String runId, String testCaseId) {
        delete(resultDir(runId, testCaseId));
    }

    /**
     * Removes the stored files of one result that {@code keep} no longer names
     * (result replaced or removed); the folder goes when nothing is kept.
     */
    public static void retainOnly(String runId, String testCaseId, Collection<ResultAttachment> keep) {
        if (!canStore(runId, testCaseId)) {
            return;
        }
        File dir = resultDir(runId, testCaseId);
        if (keep == null || keep.isEmpty()) {
            delete(dir);
            return;
        }
        Set<String> names = new HashSet<>();
        keep.forEach(a -> names.add(a.getFile()));
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (!names.contains(f.getName())) {
                try {
                    FileUtils.forceDelete(f);
                } catch (IOException e) {
                    LOG.log(Level.WARNING, "[JTM] could not delete attachment " + f, e);
                }
            }
        }
    }

    public static void deleteRun(String runId) {
        if (isSafe(runId)) {
            delete(new File(root(), runId));
        }
    }

    public static void deleteAll() {
        delete(root());
    }

    private static String segment(String s) {
        if (!isSafe(s) || s.startsWith(".")) {
            throw new IllegalArgumentException("not a safe file name: " + s);
        }
        return s;
    }

    private static boolean isSafe(String s) {
        return s != null && SAFE_SEGMENT.matcher(s).matches() && !s.equals(".") && !s.equals("..");
    }

    private static void delete(File dir) {
        try {
            if (dir.exists()) {
                FileUtils.deleteDirectory(dir);
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "[JTM] could not delete attachments " + dir, e);
        }
    }

    /** Readable size, e.g. "1.2 MB". */
    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024d);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024d * 1024d));
    }
}
