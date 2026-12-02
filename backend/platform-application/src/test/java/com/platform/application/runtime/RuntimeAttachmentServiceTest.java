package com.platform.application.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.config.RuntimeProperties;
import com.platform.application.config.TestProperties;
import com.platform.application.validation.InvalidFieldException;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.message.ImageContent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** External-URL attachments against a local server (private targets explicitly allowed here). */
class RuntimeAttachmentServiceTest {

    static HttpServer server;
    static String base;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serve("/notes.txt", "text/plain", ("x".repeat(120)).getBytes(StandardCharsets.UTF_8));
        serve("/fake.png", "text/html", "<html>hi</html>".getBytes(StandardCharsets.UTF_8));
        serve("/octet.png", "application/octet-stream", RuntimeFileTypesTest.PNG);
        serve("/big.bin", "application/zip", new byte[5000]);
        serve("/real.png", "image/png", RuntimeFileTypesTest.PNG);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    static void serve(String path, String type, byte[] body) {
        server.createContext(path, ex -> {
            ex.getResponseHeaders().add("Content-Type", type);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    RuntimeAttachmentService service(boolean allowPrivate, int maxChars) {
        RuntimeFileService files = mock(RuntimeFileService.class);
        when(files.maxBytes()).thenReturn(1000L);
        when(files.load(anyString())).thenReturn(Optional.empty());
        return new RuntimeAttachmentService(files, new RuntimeFileUrlPolicy(allowPrivate, InetAddress::getAllByName),
                new ObjectMapper(), TestProperties.bind(RuntimeProperties.class,
                        Map.of("files.max-per-turn", 10, "files.max-extracted-chars", maxChars)));
    }

    RuntimeFileRef ref(String path, String mime) {
        return new RuntimeFileRef(base + path, mime, path.substring(1), null, null);
    }

    @Test
    void textIsExtracted_andTruncatedWithANote() {
        var prepared = service(true, 50).prepare(List.of(ref("/notes.txt", "text/plain")), "read this", false, "f");
        assertThat(prepared.modelText()).startsWith("read this").contains("Attached file: notes.txt")
                .contains("x".repeat(50)).doesNotContain("x".repeat(51)).contains("[truncated: showing the first 50 of 120 characters]");
        assertThat(prepared.metadata().path("attachments").get(0).path("size").asInt()).isEqualTo(120);
    }

    @Test
    void privateTargetsAreRefusedWithoutTheFlag() {
        assertThatThrownBy(() -> service(false, 100).prepare(List.of(ref("/notes.txt", "text/plain")), null, false, "f"))
                .isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.field()).isEqualTo("f[0].url"));
    }

    @Test
    void contentTypeMismatch_isRefused_octetStreamIsSniffed() {
        assertThatThrownBy(() -> service(true, 100).prepare(List.of(ref("/fake.png", "image/png")), null, true, "f"))
                .isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.field()).isEqualTo("f[0].mimeType"));
        var prepared = service(true, 100).prepare(List.of(ref("/octet.png", "image/png")), null, true, "f");
        assertThat(prepared.contents()).hasSize(1).first().isInstanceOf(ImageContent.class);
        var noVision = service(true, 100).prepare(List.of(ref("/real.png", "image/png")), null, false, "f");
        assertThat(noVision.contents()).isEmpty();
        assertThat(noVision.modelText()).contains("[image attached: real.png");
        assertThat(noVision.debugTraces()).hasSize(1);
    }

    @Test
    void oversizedDownloadsAreRefused() {
        assertThatThrownBy(() -> service(true, 100).prepare(List.of(ref("/big.bin", "application/zip")), null, false, "f"))
                .isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.getMessage()).contains("1000 byte"));
    }

    @Test
    void parseFiles_validatesRequiredFieldsAndLimits() throws Exception {
        ObjectMapper json = new ObjectMapper();
        RuntimeAttachmentService s = service(true, 100);
        assertThatThrownBy(() -> s.parseFiles(json.readTree("[{\"url\":\"https://x.test/a\",\"filename\":\"a\"}]"), "files"))
                .isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.field()).isEqualTo("files[0].mimeType"));
        assertThatThrownBy(() -> s.parseFiles(json.readTree("[{\"url\":\"https://x.test/a\",\"filename\":\"a\",\"mimeType\":\"text/plain\",\"size\":5000}]"), "files"))
                .isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.field()).isEqualTo("files[0].size"));
        assertThat(s.parseFiles(json.readTree("[{\"url\":\"https://x.test/a\",\"filename\":\"a\",\"mimeType\":\"text/plain\",\"size\":5,\"s3Key\":\"k\"}]"), "files"))
                .containsExactly(new RuntimeFileRef("https://x.test/a", "text/plain", "a", 5L, "k"));
    }
}
