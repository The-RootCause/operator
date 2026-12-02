package com.platform.application.runtime;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RuntimeFileTypesTest {

    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};

    @Test
    void sniffsSignaturesAndText() {
        assertThat(RuntimeFileTypes.sniff(PNG)).isEqualTo("image/png");
        assertThat(RuntimeFileTypes.sniff(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})).isEqualTo("image/jpeg");
        assertThat(RuntimeFileTypes.sniff("GIF89a....".getBytes(StandardCharsets.US_ASCII))).isEqualTo("image/gif");
        assertThat(RuntimeFileTypes.sniff("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1))).isEqualTo("image/webp");
        assertThat(RuntimeFileTypes.sniff("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII))).isEqualTo("application/pdf");
        assertThat(RuntimeFileTypes.sniff("a,b\n1,2\n".getBytes(StandardCharsets.UTF_8))).isEqualTo("text");
        assertThat(RuntimeFileTypes.sniff("<!DOCTYPE html><script>x</script>".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(RuntimeFileTypes.sniff("  <svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(RuntimeFileTypes.sniff(new byte[]{1, 0, 2, 3})).isNull();
    }

    @Test
    void categoriesAndMatching() {
        assertThat(RuntimeFileTypes.categoryOf("image/png")).isEqualTo(RuntimeFileTypes.Category.IMAGE);
        assertThat(RuntimeFileTypes.categoryOf("IMAGE/JPG")).isEqualTo(RuntimeFileTypes.Category.IMAGE);
        assertThat(RuntimeFileTypes.categoryOf("application/pdf")).isEqualTo(RuntimeFileTypes.Category.DOCUMENT);
        assertThat(RuntimeFileTypes.categoryOf("text/csv; charset=utf-8")).isEqualTo(RuntimeFileTypes.Category.DOCUMENT);
        assertThat(RuntimeFileTypes.categoryOf("application/json")).isEqualTo(RuntimeFileTypes.Category.DOCUMENT);
        assertThat(RuntimeFileTypes.categoryOf("text/html")).isEqualTo(RuntimeFileTypes.Category.OTHER);
        assertThat(RuntimeFileTypes.categoryOf("application/zip")).isEqualTo(RuntimeFileTypes.Category.OTHER);
        assertThat(RuntimeFileTypes.sniffMatches("text/markdown", "text")).isTrue();
        assertThat(RuntimeFileTypes.sniffMatches("image/png", "image/jpeg")).isFalse();
        assertThat(RuntimeFileTypes.isActiveContent("image/svg+xml")).isTrue();
        assertThat(RuntimeFileTypes.isActiveContent("text/html")).isTrue();
        assertThat(RuntimeFileTypes.UPLOAD_ALLOWLIST).doesNotContain("text/html", "image/svg+xml");
    }

    @Test
    void sanitizesFilenames() {
        assertThat(RuntimeFileTypes.sanitizeFilename("../../etc/passwd")).isEqualTo("passwd");
        assertThat(RuntimeFileTypes.sanitizeFilename("C:\\x\\inv oice (1).pdf")).isEqualTo("inv_oice_1_.pdf");
        assertThat(RuntimeFileTypes.sanitizeFilename("...hidden")).isEqualTo("hidden");
        assertThat(RuntimeFileTypes.sanitizeFilename("")).isEqualTo("file");
        assertThat(RuntimeFileTypes.sanitizeFilename("a".repeat(300) + ".png")).hasSize(100).endsWith(".png");
    }

    @Test
    void ownUploadTokensAreParsedFromThePath() {
        assertThat(RuntimeFileService.tokenOf("http://app.test/v4/files/abc123/x.png")).contains("abc123");
        assertThat(RuntimeFileService.tokenOf("https://cdn.example.com/files/abc/x.png")).isEmpty();
        assertThat(RuntimeFileService.tokenOf("not a url")).isEmpty();
    }
}
