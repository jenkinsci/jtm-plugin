package io.jenkins.plugins.jtm.postbuild;

import hudson.FilePath;
import io.jenkins.plugins.jtm.core.domain.ResultAttachment;
import io.jenkins.plugins.jtm.persistence.JtmAttachmentStore;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Copies result attachments (screenshots, logs) from a build workspace into JTM.
 * Used by the JUnit import and by {@code publishJTMResults}. Only files inside the
 * workspace (checked on the agent, also against symlinks and {@code ..}), only
 * images and text logs, with the limits of {@link JtmAttachmentStore}; everything
 * else is skipped with a line in the build log.
 */
public final class WorkspaceAttachments {

    private final FilePath workspace;
    private final PrintStream log;
    private final String logPrefix;
    /** Bytes still allowed in this import / step. */
    private long budget = JtmAttachmentStore.MAX_BYTES_PER_IMPORT;

    public WorkspaceAttachments(FilePath workspace, PrintStream log, String logPrefix) {
        this.workspace = workspace;
        this.log = log;
        this.logPrefix = logPrefix;
    }

    /**
     * Replaces the stored files of one result with the given paths: absolute (must
     * lie in the workspace), else relative to {@code baseDir}, else to the workspace.
     */
    public List<ResultAttachment> copy(FilePath baseDir, String runId, String testCaseId, List<String> paths) {
        List<ResultAttachment> out = new ArrayList<>();
        if (!JtmAttachmentStore.canStore(runId, testCaseId)) {
            log.println(logPrefix + " " + testCaseId + ": attachments skipped, id not usable as a folder name");
            return out;
        }
        JtmAttachmentStore.clearResult(runId, testCaseId);
        File dir = JtmAttachmentStore.resultDir(runId, testCaseId);
        for (String path : paths) {
            if (path == null || path.isBlank()) {
                continue;
            }
            if (out.size() >= JtmAttachmentStore.MAX_FILES_PER_RESULT) {
                log.println(logPrefix + " " + testCaseId + ": more than "
                    + JtmAttachmentStore.MAX_FILES_PER_RESULT + " attachments, rest skipped");
                break;
            }
            String name = fileName(path);
            ResultAttachment.Kind kind = JtmAttachmentStore.kindOf(name);
            if (kind == null) {
                continue; // e.g. trace.zip, video.webm: not kept
            }
            try {
                FilePath file = resolve(baseDir, path);
                if (file == null) {
                    log.println(logPrefix + " " + testCaseId + ": attachment not found in the workspace: " + path);
                    continue;
                }
                long size = file.length();
                if (size > JtmAttachmentStore.MAX_FILE_BYTES || size > budget) {
                    log.println(logPrefix + " " + testCaseId + ": attachment too large, skipped: " + path);
                    continue;
                }
                Files.createDirectories(dir.toPath());
                String stored = JtmAttachmentStore.storedName(out.size(), name);
                try (OutputStream os = Files.newOutputStream(new File(dir, stored).toPath())) {
                    file.copyTo(os);
                }
                budget -= size;
                out.add(new ResultAttachment(name, stored, kind, size));
            } catch (IOException e) {
                log.println(logPrefix + " " + testCaseId + ": could not copy attachment " + path + ": " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return out;
    }

    /** Output as stored with a result: without attachment lines, the last 64 KB. */
    public static String output(String text) {
        return JUnitXmlImportParser.tail(JUnitXmlImportParser.withoutAttachmentLines(text));
    }

    static String fileName(String path) {
        String name = path.replace('\\', '/');
        return name.substring(name.lastIndexOf('/') + 1);
    }

    /** The workspace file for a path, or null if none exists inside the workspace. */
    FilePath resolve(FilePath baseDir, String path) throws IOException, InterruptedException {
        String ws = workspace.absolutize().getRemote().replace('\\', '/').replaceAll("/+$", "");
        String p = path.replace('\\', '/');
        List<String> candidates = new ArrayList<>();
        if (p.startsWith("/") || p.matches("^[A-Za-z]:/.*")) {
            if (!p.startsWith(ws + "/")) {
                return null;
            }
            candidates.add(p.substring(ws.length() + 1));
        } else {
            if (baseDir != null) {
                String dir = baseDir.absolutize().getRemote().replace('\\', '/');
                if (dir.equals(ws)) {
                    candidates.add(p);
                } else if (dir.startsWith(ws + "/")) {
                    candidates.add(dir.substring(ws.length() + 1) + "/" + p);
                }
            }
            candidates.add(p);
        }
        for (String rel : candidates) {
            try {
                FilePath f = workspace.child(rel);
                // isDescendant resolves "..", and symlinks on the agent
                if (f.exists() && !f.isDirectory() && workspace.isDescendant(rel)) {
                    return f;
                }
            } catch (IOException e) {
                // not resolvable (e.g. invalid on this OS): try the next candidate
            }
        }
        return null;
    }
}
