package io.jenkins.plugins.jtm.export;

import io.jenkins.plugins.jtm.JtmJenkinsExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.jvnet.hudson.test.JenkinsRule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(JtmJenkinsExtension.class)
public class JtmExportBrandingStoreTest {

    private static final byte[] LOGO = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    private final JtmExportBrandingStore store = JtmExportBrandingStore.get();

    @Test
    public void noLogo_initially(JenkinsRule j) {
        assertThat(store.hasLogo()).isFalse();
        assertThat(store.readMeta()).isEmpty();
        assertThat(store.readLogoBytes()).isEmpty();
        assertThat(store.getLogoMimeType()).isEmpty();
    }

    @Test
    public void saveLogo_roundTripsBytesAndMetadata(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "image/png", "Company Logo.PNG");

        assertThat(store.hasLogo()).isTrue();
        assertThat(store.readLogoBytes()).hasValue(LOGO);
        assertThat(store.getLogoMimeType()).hasValue("image/png");
        JtmExportBranding meta = store.readMeta().orElseThrow();
        assertThat(meta.getStoredFileName()).isEqualTo("logo.png");
        assertThat(meta.getUploadedAt()).isNotNull();
        assertThat(brandingDir(j).resolve("logo.png")).exists();
    }

    @Test
    public void extension_fallsBackToMimeType(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "image/jpeg", null);
        assertThat(store.readMeta().orElseThrow().getStoredFileName()).isEqualTo("logo.jpg");

        store.saveLogo(LOGO, "image/svg+xml", "logo.toolongext");
        assertThat(store.readMeta().orElseThrow().getStoredFileName()).isEqualTo("logo.svg");

        store.saveLogo(LOGO, "application/x-unknown", "noextension");
        assertThat(store.readMeta().orElseThrow().getStoredFileName()).isEqualTo("logo.bin");
    }

    @Test
    public void nullMimeType_isStoredAsOctetStream(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, null, null);
        assertThat(store.readMeta().orElseThrow().getStoredFileName()).isEqualTo("logo.bin");
        assertThat(store.readMeta().orElseThrow().getMimeType()).isEqualTo("application/octet-stream");
        // not an image type → never offered for the HTML export
        assertThat(store.getLogoMimeType()).isEmpty();
    }

    @Test
    public void mimeType_isNormalisedToKnownImageTypes(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "IMAGE/JPG; charset=binary", "a.jpg");
        assertThat(store.getLogoMimeType()).hasValue("image/jpeg");

        store.saveLogo(LOGO, "image/x-png", "a.png");
        assertThat(store.getLogoMimeType()).hasValue("image/png");

        store.saveLogo(LOGO, "image/pjpeg", "a.jpg");
        assertThat(store.getLogoMimeType()).hasValue("image/jpeg");

        // a forged type never reaches the caller; the stored file's extension decides instead
        store.saveLogo(LOGO, "image/png\" onerror=\"alert(1)", "a.png");
        assertThat(store.getLogoMimeType()).hasValue("image/png");

        store.saveLogo(LOGO, "image/png\" onerror=\"alert(1)", "noextension");
        assertThat(store.getLogoMimeType()).isEmpty();
    }

    @Test
    public void genericMimeType_isDerivedFromFileExtension(JenkinsRule j) throws Exception {
        // Windows browsers often send application/octet-stream for .svg / .webp
        store.saveLogo(LOGO, "application/octet-stream", "Company.SVG");
        assertThat(store.getLogoMimeType()).hasValue("image/svg+xml");
        assertThat(store.readMeta().orElseThrow().getMimeType()).isEqualTo("image/svg+xml");

        store.saveLogo(LOGO, "application/octet-stream", "logo.webp");
        assertThat(store.getLogoMimeType()).hasValue("image/webp");
    }

    @Test
    public void legacyMetadataWithGenericMimeType_usesStoredFileExtension(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "image/svg+xml", "a.svg");
        Path meta = brandingDir(j).resolve("branding.json");
        Files.writeString(meta, Files.readString(meta).replace("image/svg+xml", "application/octet-stream"));

        assertThat(store.getLogoMimeType()).hasValue("image/svg+xml");
    }

    @Test
    public void storedMetadataWithForeignMimeType_isNotReturned(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "image/png", "a.png");
        Path meta = brandingDir(j).resolve("branding.json");
        Files.writeString(meta, Files.readString(meta).replace("image/png", "text/html\\\"><script>"));

        // only the safe type derived from the stored file name, never the foreign value
        assertThat(store.getLogoMimeType()).hasValue("image/png");
    }

    @Test
    public void saveLogo_newFormat_removesOldLogoFile(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "image/png", "a.png");
        store.saveLogo(LOGO, "image/svg+xml", "a.svg");

        assertThat(brandingDir(j).resolve("logo.svg")).exists();
        assertThat(brandingDir(j).resolve("logo.png")).doesNotExist();
    }

    @Test
    public void saveLogo_rejectsEmptyAndTooLargeFiles(JenkinsRule j) {
        assertThatThrownBy(() -> store.saveLogo(null, "image/png", "a.png")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> store.saveLogo(new byte[0], "image/png", "a.png")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> store.saveLogo(new byte[2 * 1024 * 1024 + 1], "image/png", "a.png"))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("too large");
        assertThat(store.hasLogo()).isFalse();
    }

    @Test
    public void clearLogo_removesFileAndMetadata(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "image/png", "a.png");
        store.clearLogo();

        assertThat(store.hasLogo()).isFalse();
        assertThat(store.readMeta()).isEmpty();
        assertThat(brandingDir(j).resolve("logo.png")).doesNotExist();

        // clearing again is a no-op
        store.clearLogo();
    }

    @Test
    public void corruptMetadata_isTreatedAsNoLogo(JenkinsRule j) throws Exception {
        Path dir = brandingDir(j);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("branding.json"), "{ not json");

        assertThat(store.readMeta()).isEmpty();
        assertThat(store.hasLogo()).isFalse();
    }

    @Test
    public void missingLogoFile_isTreatedAsNoLogo(JenkinsRule j) throws Exception {
        store.saveLogo(LOGO, "image/png", "a.png");
        Files.delete(brandingDir(j).resolve("logo.png"));

        assertThat(store.readMeta()).isPresent();
        assertThat(store.hasLogo()).isFalse();
    }

    private static Path brandingDir(JenkinsRule j) {
        return j.jenkins.getRootDir().toPath().resolve("jtm").resolve("branding");
    }
}
