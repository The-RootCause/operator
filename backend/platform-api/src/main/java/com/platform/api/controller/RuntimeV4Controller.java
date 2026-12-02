package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.apikey.RuntimeApiKeyPrincipal;
import com.platform.application.runtime.RuntimeApiException;
import com.platform.application.runtime.RuntimeFileRef;
import com.platform.application.runtime.RuntimeFileService;
import com.platform.application.runtime.RuntimeInteractService;
import com.platform.application.runtime.RuntimeInteractService.InteractRequest;
import com.platform.application.runtime.RuntimeInteractService.Prepared;
import com.platform.application.runtime.RuntimeSessionPrincipal;
import com.platform.application.runtime.RuntimeSessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import reactor.core.Disposable;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Voiceflow V4 session-first runtime, drop-in for {@code general-runtime.voiceflow.com}: create a
 * session with a project runtime API key, then interact with the returned {@code sessionKey}
 * (HTTP or SSE). See {@link RuntimeSessionService} / {@link RuntimeInteractService} for semantics
 * and {@code docs/voiceflow-v4-compat.md} for the contract and deviations.
 */
@RestController
@Tag(name = "Runtime V4 (Voiceflow-compatible)", description = "Sessions, interact (HTTP + SSE) and attachments")
public class RuntimeV4Controller {

    private static final Logger log = LoggerFactory.getLogger(RuntimeV4Controller.class);
    private static final long STREAM_TIMEOUT_MS = Duration.ofMinutes(10).toMillis();

    private final RuntimeSessionService sessions;
    private final RuntimeInteractService interact;
    private final RuntimeFileService files;
    private final ObjectMapper objectMapper;

    public RuntimeV4Controller(RuntimeSessionService sessions, RuntimeInteractService interact, RuntimeFileService files,
                               ObjectMapper objectMapper) {
        this.sessions = sessions;
        this.interact = interact;
        this.files = files;
        this.objectMapper = objectMapper;
    }

    /** {@code {"userID": "...", "variables": {...}}}. */
    public record CreateSessionBody(String userID, JsonNode variables) {
    }

    /** V4 action: {@code type}, {@code payload}; {@code diagramID}/{@code time}/{@code metadata} are accepted and ignored. */
    public record Action(String type, JsonNode payload, String diagramID, JsonNode time, JsonNode metadata) {
    }

    /** {@code {"action": {...}, "variables": {...}, "config": {"debug": true}}}. */
    public record InteractBody(Action action, JsonNode variables, JsonNode config) {
    }

    // ---------------------------------------------------------------------------------------------
    // Sessions (project runtime API key)

    @Operation(summary = "Create a session in an environment",
            description = "`Authorization: <project runtime API key>`. `environmentID` = environment UUID or alias "
                    + "(name or branch, case-insensitive). Returns `{sessionKey, transcriptID, versionID}`; a new "
                    + "session for the same userID + environment ends the previous one (`replaced`).")
    @PostMapping("/v4/sessions/{projectID}/environments/{environmentID}")
    public Map<String, Object> createInEnvironment(@PathVariable("projectID") String projectId,
                                                   @PathVariable("environmentID") String environmentId,
                                                   @RequestBody(required = false) CreateSessionBody body,
                                                   Authentication authentication) {
        return created(sessions.create(apiKey(authentication).projectId(), projectId, environmentId,
                body == null ? null : body.userID(), body == null ? null : body.variables()));
    }

    @Operation(summary = "Create a session (traffic-split routed)",
            description = "Like the environment variant, but starts from the project's default environment and routes "
                    + "the userID through its traffic split (deterministic per userID).")
    @PostMapping("/v4/sessions/{projectID}")
    public Map<String, Object> create(@PathVariable("projectID") String projectId,
                                      @RequestBody(required = false) CreateSessionBody body,
                                      Authentication authentication) {
        return created(sessions.create(apiKey(authentication).projectId(), projectId, null,
                body == null ? null : body.userID(), body == null ? null : body.variables()));
    }

    private static Map<String, Object> created(RuntimeSessionService.CreatedSession session) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sessionKey", session.sessionKey());
        body.put("transcriptID", session.transcriptId().toString());
        body.put("versionID", session.versionId());
        return body;
    }

    // ---------------------------------------------------------------------------------------------
    // Interact (sessionKey)

    @Operation(summary = "Interact (non-streaming)",
            description = "`Authorization: <sessionKey>`. Body `{action:{type,payload}, variables?}`. Returns "
                    + "`{traces:[...]}`. `?debug=true` (or `config.debug`) adds `debug` traces.")
    @PostMapping("/v4/interact")
    public Map<String, Object> interact(@RequestBody(required = false) InteractBody body,
                                        @RequestParam(value = "debug", required = false) Boolean debug,
                                        Authentication authentication) {
        Prepared prepared = interact.prepare(session(authentication), request(body, debug));
        return Map.of("traces", interact.run(prepared));
    }

    @Operation(summary = "Interact (SSE stream)",
            description = "Same request as /v4/interact. Response `text/event-stream`: `event: trace` frames "
                    + "(`completion` start/content/end while the model generates, then the full `text` trace), "
                    + "then `event: end` with `data: {}`.")
    @PostMapping(value = "/v4/interact/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<ResponseBodyEmitter> stream(@RequestBody(required = false) InteractBody body,
                                                      @RequestParam(value = "debug", required = false) Boolean debug,
                                                      Authentication authentication) {
        // Validation and pre-turn effects happen here, so 400/404/409 are plain HTTP errors.
        Prepared prepared = interact.prepare(session(authentication), request(body, debug));
        ResponseBodyEmitter emitter = new ResponseBodyEmitter(STREAM_TIMEOUT_MS);
        AtomicReference<Disposable> subscription = new AtomicReference<>();
        AtomicBoolean closed = new AtomicBoolean(false);
        Runnable cancel = () -> {
            closed.set(true);
            Disposable d = subscription.get();
            if (d != null) {
                d.dispose();
            }
        };
        emitter.onTimeout(cancel);
        emitter.onError(error -> cancel.run());
        emitter.onCompletion(() -> closed.set(true));
        subscription.set(interact.stream(prepared)
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(
                        trace -> sendFrame(emitter, closed, cancel, "trace", trace),
                        error -> {
                            log.warn("V4 stream failed: {}", error.toString());
                            sendFrame(emitter, closed, cancel, "trace", Map.of("type", "debug", "payload",
                                    Map.of("type", "error", "message", "The agent turn failed.", "level", "error")));
                            finish(emitter, closed, cancel);
                        },
                        () -> finish(emitter, closed, cancel)));
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    private void finish(ResponseBodyEmitter emitter, AtomicBoolean closed, Runnable cancel) {
        if (sendRaw(emitter, closed, cancel, "event: end\ndata: {}\n\n")) {
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
                // already closed by the client
            }
        }
    }

    private void sendFrame(ResponseBodyEmitter emitter, AtomicBoolean closed, Runnable cancel, String event, Object data) {
        String json;
        try {
            json = objectMapper.writeValueAsString(data);
        } catch (IOException e) {
            log.warn("Could not serialize a V4 trace: {}", e.getMessage());
            return;
        }
        sendRaw(emitter, closed, cancel, "event: " + event + "\ndata: " + json + "\n\n");
    }

    /** Writes and flushes one SSE frame; a client disconnect cancels the subscription quietly. */
    private boolean sendRaw(ResponseBodyEmitter emitter, AtomicBoolean closed, Runnable cancel, String frame) {
        if (closed.get()) {
            return false;
        }
        try {
            emitter.send(frame.getBytes(StandardCharsets.UTF_8), MediaType.TEXT_EVENT_STREAM);
            return true;
        } catch (IOException | IllegalStateException disconnected) {
            log.debug("V4 stream client went away: {}", disconnected.toString());
            cancel.run();
            return false;
        }
    }

    private static InteractRequest request(InteractBody body, Boolean debugParam) {
        if (body == null || body.action() == null) {
            throw RuntimeApiException.badRequest("action", "action is required: {\"action\": {\"type\": \"...\", \"payload\": ...}}.");
        }
        boolean debug = Boolean.TRUE.equals(debugParam)
                || (body.config() != null && body.config().path("debug").asBoolean(false));
        return new InteractRequest(body.action().type(), body.action().payload(), body.variables(), debug);
    }

    // ---------------------------------------------------------------------------------------------
    // Attachments

    @Operation(summary = "Upload an attachment",
            description = "`Authorization: <sessionKey>`, multipart field `file`. Returns `{url, s3Key, filename, "
                    + "mimeType, size}` for a `file` action. Images (png/jpeg/webp/gif), PDF and text-like files only.")
    @PostMapping(path = {"/v4/interact/upload", "/v4/sessions/upload"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public RuntimeFileRef upload(@RequestParam("file") MultipartFile file, Authentication authentication) throws IOException {
        if (file.getSize() > files.maxBytes()) {
            throw new RuntimeApiException(413, "file_too_large", "File exceeds the " + files.maxBytes() + " byte limit.", "file");
        }
        return files.upload(session(authentication), file.getOriginalFilename(), file.getContentType(), file.getBytes());
    }

    @Operation(summary = "Download an attachment",
            description = "Public (the token is unguessable). Images/PDF inline, everything else as an attachment; "
                    + "`X-Content-Type-Options: nosniff`; HTML/SVG are never served inline.")
    @GetMapping("/v4/files/{token}/{filename}")
    public ResponseEntity<Resource> file(@PathVariable String token, @PathVariable String filename) {
        RuntimeFileService.ServedFile served = files.serve(token)
                .orElseThrow(() -> new NoSuchElementException("File not found or expired."));
        ContentDisposition disposition = (served.inline() ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(served.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, served.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; img-src 'self'; sandbox")
                .cacheControl(served.inline() ? CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate() : CacheControl.noStore())
                .contentLength(served.size())
                .body(new FileSystemResource(served.path()));
    }

    // ---------------------------------------------------------------------------------------------

    private static RuntimeApiKeyPrincipal apiKey(Authentication authentication) {
        return (RuntimeApiKeyPrincipal) authentication.getPrincipal();
    }

    private static RuntimeSessionPrincipal session(Authentication authentication) {
        return (RuntimeSessionPrincipal) authentication.getPrincipal();
    }
}
