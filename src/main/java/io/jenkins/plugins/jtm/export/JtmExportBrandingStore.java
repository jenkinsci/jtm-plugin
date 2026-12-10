package io.jenkins.plugins.jtm.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jenkins.model.Jenkins;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Persists export branding (company logo) once under {@code $JENKINS_HOME/jtm/branding/}.
 */
public final class JtmExportBrandingStore {

    private static final Logger LOG = Logger.getLogger(JtmExportBrandingStore.class.getName());
    private static final String META = "branding.json";
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper()
        .registerModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private JtmExportBrandingStore() {}

    public static JtmExportBrandingStore get() {
        return Holder.INSTANCE;
    }

    private static final class Holder {
        private static final JtmExportBrandingStore INSTANCE = new JtmExportBrandingStore();
    }

    private Path brandingDir() {
        return Path.of(Jenkins.get().getRootDir().getPath(), "jtm", "branding");
    }

    private Path metaFile() {
        return brandingDir().resolve(META);
    }

    public Optional<JtmExportBranding> readMeta() {
        Path f = metaFile();
        if (!Files.isRegularFile(f)) {
            return Optional.empty();
        }
        try {
            return Optional.of(JSON.readValue(f.toFile(), JtmExportBranding.class));
        } catch (IOException e) {
            LOG.log(Level.WARNING, "[JTM] Failed to read branding metadata", e);
            return Optional.empty();
        }
    }

    public Optional<byte[]> readLogoBytes() {
        Optional<JtmExportBranding> meta = readMeta();
        if (meta.isEmpty() || meta.get().getStoredFileName() == null) {
            return Optional.empty();
        }
        Path p = brandingDir().resolve(meta.get().getStoredFileName());
        if (!Files.isRegularFile(p)) {
            return Optional.empty();
        }
        try {
            byte[] b = Files.readAllBytes(p);
            if (b.length > MAX_BYTES) {
                return Optional.empty();
            }
            return Optional.of(b);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "[JTM] Failed to read branding logo file", e);
            return Optional.empty();
        }
    }

    /**
     * MIME type of the stored logo, always one of the supported image types. Browsers often send
     * a generic type (e.g. {@code application/octet-stream} for .svg/.webp on Windows), so when the
     * declared type is not a known image type, the stored file's extension decides.
     */
    public Optional<String> getLogoMimeType() {
        return readMeta().flatMap(m -> resolveImageMime(m.getMimeType(), m.getStoredFileName()));
    }

    private static Optional<String> resolveImageMime(String declared, String fileName) {
        Optional<String> byType = imageMimeType(declared);
        return byType.isPresent() ? byType : imageMimeTypeForFileName(fileName);
    }

    /** Supported image MIME type for a file name's extension, if any. */
    static Optional<String> imageMimeTypeForFileName(String fileName) {
        if (fileName == null) {
            return Optional.empty();
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot < 0) {
            return Optional.empty();
        }
        switch (lower.substring(dot)) {
            case ".png":
                return Optional.of("image/png");
            case ".jpg":
            case ".jpeg":
                return Optional.of("image/jpeg");
            case ".gif":
                return Optional.of("image/gif");
            case ".svg":
                return Optional.of("image/svg+xml");
            case ".webp":
                return Optional.of("image/webp");
            default:
                return Optional.empty();
        }
    }

    /**
     * Normalises an uploaded MIME type to one of the supported image types
     * ({@code image/png|jpeg|gif|svg+xml|webp}); anything else is rejected.
     */
    public static Optional<String> imageMimeType(String mimeType) {
        if (mimeType == null) {
            return Optional.empty();
        }
        String m = mimeType.trim().toLowerCase(Locale.ROOT);
        int semi = m.indexOf(';');
        if (semi >= 0) {
            m = m.substring(0, semi).trim();
        }
        switch (m) {
            case "image/png":
            case "image/gif":
            case "image/svg+xml":
            case "image/webp":
                return Optional.of(m);
            case "image/x-png":
                return Optional.of("image/png");
            case "image/svg":
                return Optional.of("image/svg+xml");
            case "image/jpeg":
            case "image/jpg":
            case "image/pjpeg":
                return Optional.of("image/jpeg");
            default:
                return Optional.empty();
        }
    }

    public boolean hasLogo() {
        return readLogoBytes().isPresent();
    }

    public void saveLogo(byte[] data, String mimeType, String originalHint) throws IOException {
        if (data == null || data.length == 0) {
            throw new IOException("Empty file");
        }
        if (data.length > MAX_BYTES) {
            throw new IOException("Logo file too large (max 2 MB)");
        }
        String ext = extensionForMime(mimeType, originalHint);
        Files.createDirectories(brandingDir());
        String fileName = "logo" + ext;
        Path target = brandingDir().resolve(fileName);
        Optional<String> previous = readMeta().map(JtmExportBranding::getStoredFileName);
        Files.write(target, data);
        // A new format (e.g. logo.png → logo.svg) must not leave the old file behind.
        if (previous.isPresent() && !previous.get().equals(fileName)) {
            Path dir = brandingDir();
            Path old = dir.resolve(previous.get()).normalize();
            if (dir.equals(old.getParent())) {
                Files.deleteIfExists(old);
            }
        }

        JtmExportBranding m = new JtmExportBranding();
        m.setStoredFileName(fileName);
        m.setMimeType(resolveImageMime(mimeType, fileName).orElse("application/octet-stream"));
        m.setUploadedAt(Instant.now());
        JSON.writeValue(metaFile().toFile(), m);
    }

    public void clearLogo() throws IOException {
        Optional<JtmExportBranding> meta = readMeta();
        if (meta.isPresent() && meta.get().getStoredFileName() != null) {
            Path p = brandingDir().resolve(meta.get().getStoredFileName());
            Files.deleteIfExists(p);
        }
        Files.deleteIfExists(metaFile());
    }

    private static String extensionForMime(String mimeType, String originalHint) {
        if (originalHint != null) {
            String lower = originalHint.toLowerCase(Locale.ROOT);
            int dot = lower.lastIndexOf('.');
            if (dot >= 0 && dot < lower.length() - 1) {
                String ext = lower.substring(dot);
                if (ext.length() <= 6 && ext.matches("\\.[a-z0-9]+")) {
                    return ext;
                }
            }
        }
        if (mimeType == null) {
            return ".bin";
        }
        switch (mimeType.toLowerCase(Locale.ROOT)) {
            case "image/png":
                return ".png";
            case "image/jpeg":
            case "image/jpg":
                return ".jpg";
            case "image/gif":
                return ".gif";
            case "image/svg+xml":
                return ".svg";
            case "image/webp":
                return ".webp";
            default:
                return ".bin";
        }
    }
}
