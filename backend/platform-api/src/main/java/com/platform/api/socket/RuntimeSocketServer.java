package com.platform.api.socket;

import com.corundumstudio.socketio.Configuration;
import com.corundumstudio.socketio.SocketConfig;
import com.corundumstudio.socketio.SocketIOClient;
import com.corundumstudio.socketio.SocketIOServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.platform.application.apikey.RuntimeApiKeyPrincipal;
import com.platform.application.apikey.RuntimeApiKeyService;
import com.platform.application.handoff.HandoffEventPublisher;
import com.platform.application.runtime.HandoffPort;
import com.platform.application.runtime.RuntimeApiException;
import com.platform.application.runtime.RuntimeInteractService;
import com.platform.application.runtime.RuntimeInteractService.InteractRequest;
import com.platform.application.runtime.RuntimeInteractService.Prepared;
import com.platform.application.runtime.RuntimeSessionEndedEvent;
import com.platform.application.runtime.RuntimeSessionPrincipal;
import com.platform.application.runtime.RuntimeSessionService;
import com.platform.application.validation.InvalidFieldException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Voiceflow V4 <b>Socket.IO</b> runtime ({@code docs/voiceflow-v4-compat.md} part 3): a
 * netty-socketio server on its own port ({@code platform.runtime.socket.port}, default 28082 on a
 * host run, published as 28082 by compose) and path {@code /v4/interact/socket}, speaking
 * Engine.IO 4 (socket.io-client v4) and 3.
 *
 * <p><b>Events.</b> Client → server: {@code client.start} {@code {userID, projectID, environmentID,
 * sessionKey|null, authorization?, config:{modality, completionEvents, debug?}}} (sent on every
 * (re)connect), {@code session.create} {@code {variables?}}, {@code action.send}
 * {@code {messageID, action, variables?}}. Server → client: {@code client.started}
 * {@code {versionID, newSessionRequired}}, {@code session.created} {@code {sessionKey, transcriptID,
 * turnID}}, {@code action.status} {@code {status: accepted|rejected, messageID, reason?, message?}},
 * {@code action.trace} {@code {messageID, trace}} (human-agent pushes carry {@code messageID: null}),
 * {@code session.ended} {@code {reason}}, {@code server.restart} {@code {action}} and {@code error}
 * {@code {code, error}}.
 *
 * <p><b>Turns</b> go through exactly the HTTP path: {@link RuntimeInteractService#prepare} then
 * {@link RuntimeInteractService#stream}; {@code completion} traces only with
 * {@code config.completionEvents}. <b>Auth</b>: resuming needs a live {@code sessionKey} of the same
 * project + environment + userID; {@code session.create} needs {@code authorization} = a runtime API
 * key of {@code projectID} (there is no public-widget flag, so a key is always required). The key is
 * only ever what the client sent. <b>Limits</b>: {@code action.send} token bucket per socket
 * ({@code rate-limit-per-second}, default 5), a message size cap ({@code max-message-bytes}, 64 KiB;
 * twice that is the hard transport frame limit), sockets without {@code client.start} after
 * {@code start-timeout} (30 s) or idle for {@code idle-timeout} (30 min) are closed.
 *
 * <p><b>Single instance.</b> Handoff pushes ({@link HandoffEventPublisher}) and
 * {@code session.ended} ({@link RuntimeSessionEndedEvent}) are in-process: run one backend instance,
 * or sticky sessions, for those to reach every socket.
 */
@Component
@ConditionalOnProperty(name = "platform.runtime.socket.enabled", havingValue = "true", matchIfMissing = true)
public class RuntimeSocketServer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RuntimeSocketServer.class);
    private static final long TURN_TIMEOUT_MINUTES = 10;

    private final RuntimeSessionService sessions;
    private final RuntimeInteractService interact;
    private final RuntimeApiKeyService apiKeys;
    private final HandoffEventPublisher handoffEvents;
    private final ObjectMapper objectMapper;

    private final String host;
    private final int port;
    private final String path;
    private final String allowedOrigin;
    private final int maxMessageBytes;
    private final double actionsPerSecond;
    private final Duration idleTimeout;
    private final Duration startTimeout;
    private final long shutdownGraceMillis;

    private final Map<UUID, RuntimeSocketConnection> connections = new ConcurrentHashMap<>();
    private final ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor();
    private ScheduledExecutorService janitor;
    private SocketIOServer server;
    private volatile boolean running;

    public RuntimeSocketServer(RuntimeSessionService sessions, RuntimeInteractService interact,
                               RuntimeApiKeyService apiKeys, HandoffEventPublisher handoffEvents,
                               ObjectMapper objectMapper, RuntimeSocketProperties properties) {
        this.sessions = sessions;
        this.interact = interact;
        this.apiKeys = apiKeys;
        this.handoffEvents = handoffEvents;
        this.objectMapper = objectMapper;
        this.host = properties.host();
        this.port = properties.port();
        this.path = properties.path();
        String allowedOrigin = properties.allowedOrigin();
        this.allowedOrigin = allowedOrigin == null || allowedOrigin.isBlank() ? null : allowedOrigin.trim();
        this.maxMessageBytes = properties.maxMessageBytes();
        this.actionsPerSecond = properties.rateLimitPerSecond();
        this.idleTimeout = properties.idleTimeout();
        this.startTimeout = properties.startTimeout();
        this.shutdownGraceMillis = properties.shutdownGrace().toMillis();
    }

    // ---------------------------------------------------------------------------------------------
    // Lifecycle

    @Override
    public void start() {
        Configuration config = new Configuration();
        config.setHostname(host);
        config.setPort(port);
        config.setContext(path);
        // CORS for the polling transport: echo the request Origin (no cookies are used; auth is in
        // the events), or a fixed origin when configured.
        config.setOrigin(allowedOrigin);
        config.setMaxFramePayloadLength(maxMessageBytes * 2);
        config.setMaxHttpContentLength(maxMessageBytes * 2);
        SocketConfig socketConfig = new SocketConfig();
        socketConfig.setReuseAddress(true);
        config.setSocketConfig(socketConfig);

        server = new SocketIOServer(config);
        server.addConnectListener(client -> connections.put(client.getSessionId(),
                new RuntimeSocketConnection(client, tasks, actionsPerSecond)));
        server.addDisconnectListener(client -> {
            RuntimeSocketConnection connection = connections.remove(client.getSessionId());
            if (connection != null) {
                connection.close();
            }
        });
        server.addEventListener("client.start", JsonNode.class, (client, data, ack) ->
                withConnection(client, c -> c.enqueue(() -> clientStart(c, data))));
        server.addEventListener("session.create", JsonNode.class, (client, data, ack) ->
                withConnection(client, c -> c.enqueue(() -> sessionCreate(c, data))));
        server.addEventListener("action.send", JsonNode.class, (client, data, ack) ->
                withConnection(client, c -> actionSend(c, data)));
        server.start();
        janitor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "v4-socket-janitor");
            thread.setDaemon(true);
            return thread;
        });
        long every = Math.max(1, Math.min(15, startTimeout.toSeconds()));
        janitor.scheduleWithFixedDelay(this::closeIdle, every, every, TimeUnit.SECONDS);
        running = true;
        log.info("V4 Socket.IO runtime listening on {}:{}{}", host, port, path);
    }

    /** Graceful shutdown: every socket gets {@code server.restart {action}} (its in-flight action, for replay). */
    @Override
    public void stop() {
        running = false;
        if (server == null) {
            return;
        }
        for (RuntimeSocketConnection connection : connections.values()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("action", connection.inFlightAction);
            emit(connection, "server.restart", body);
        }
        if (!connections.isEmpty() && shutdownGraceMillis > 0) {
            try {
                Thread.sleep(shutdownGraceMillis); // let the frames flush before the event loops close
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        connections.values().forEach(RuntimeSocketConnection::close);
        connections.clear();
        if (janitor != null) {
            janitor.shutdownNow();
        }
        server.stop();
        tasks.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void withConnection(SocketIOClient client, Consumer<RuntimeSocketConnection> body) {
        RuntimeSocketConnection connection = connections.get(client.getSessionId());
        if (connection != null) {
            connection.touch();
            body.accept(connection);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // client.start

    void clientStart(RuntimeSocketConnection c, JsonNode data) {
        String userId = text(data, "userID");
        String projectRef = text(data, "projectID");
        String environmentRef = text(data, "environmentID");
        if (userId == null || userId.isBlank() || projectRef == null || environmentRef == null || environmentRef.isBlank()) {
            error(c, "bad_request", "client.start needs userID, projectID and environmentID.");
            return;
        }
        UUID projectId;
        try {
            projectId = UUID.fromString(projectRef.trim());
        } catch (IllegalArgumentException e) {
            error(c, "project_not_found", "Project not found: " + projectRef);
            return;
        }
        JsonNode config = data.path("config");
        String modality = text(config, "modality");
        modality = modality == null ? "chat" : modality.trim().toLowerCase(Locale.ROOT);
        if ("voice".equals(modality)) {
            error(c, "modality_not_supported",
                    "Voice modality is not supported: this platform has no speech recognition or synthesis. Use \"chat\" or \"api\".");
            return;
        }
        if (!"chat".equals(modality) && !"api".equals(modality)) {
            error(c, "bad_request", "config.modality must be \"api\", \"chat\" or \"voice\".");
            return;
        }

        RuntimeApiKeyPrincipal apiKey = null;
        String authorization = text(data, "authorization");
        if (authorization != null && !authorization.isBlank()) {
            String raw = authorization.trim();
            apiKey = apiKeys.authenticate(raw).filter(k -> k.projectId().equals(projectId)).orElse(null);
            if (apiKey == null) {
                error(c, "unauthorized", "Invalid, revoked or other-project runtime API key.");
                return;
            }
        }

        c.unbindSession();
        c.userId = userId;
        c.projectId = projectId;
        c.environmentRef = environmentRef;
        c.completionEvents = config.path("completionEvents").asBoolean(false);
        c.debug = config.path("debug").asBoolean(false);
        c.apiKey = apiKey;
        c.started = true;

        String sessionKey = text(data, "sessionKey");
        RuntimeSessionPrincipal resumed = sessionKey == null ? null : resumable(sessionKey.trim(), projectId, environmentRef, userId);
        if (resumed != null) {
            bind(c, sessionKey.trim(), resumed);
            emit(c, "client.started", started(sessions.versionIdOf(resumed.sessionId()), false));
            return;
        }
        String versionId = null;
        if (apiKey != null) {
            try {
                versionId = sessions.currentVersionId(sessions.resolveEnvironmentId(projectId, environmentRef));
            } catch (RuntimeException e) {
                c.started = false;
                fail(c, null, e);
                return;
            }
        }
        emit(c, "client.started", started(versionId, true));
    }

    /** The live session behind {@code sessionKey} if it belongs to this project, environment and user. */
    private RuntimeSessionPrincipal resumable(String sessionKey, UUID projectId, String environmentRef, String userId) {
        if (!(sessions.authenticate(sessionKey) instanceof RuntimeSessionService.AuthResult.Ok ok)) {
            return null;
        }
        RuntimeSessionPrincipal principal = ok.principal();
        if (!principal.projectId().equals(projectId) || !principal.userId().equals(userId)) {
            return null;
        }
        try {
            if (!sessions.resolveEnvironmentId(projectId, environmentRef).equals(principal.environmentId())) {
                return null;
            }
            sessions.keepAlive(principal.sessionId());
        } catch (RuntimeException e) {
            return null;
        }
        return principal;
    }

    private static Map<String, Object> started(String versionId, boolean newSessionRequired) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("versionID", versionId);
        body.put("newSessionRequired", newSessionRequired);
        return body;
    }

    // ---------------------------------------------------------------------------------------------
    // session.create

    void sessionCreate(RuntimeSocketConnection c, JsonNode data) {
        if (!c.started) {
            error(c, "not_started", "Send client.start first.");
            return;
        }
        RuntimeApiKeyPrincipal apiKey = c.apiKey;
        if (apiKey == null) {
            error(c, "unauthorized", "session.create needs client.start.authorization: a runtime API key of this project.");
            return;
        }
        try {
            JsonNode variables = data == null ? null : data.get("variables");
            RuntimeSessionService.CreatedSession created = sessions.create(apiKey.projectId(), c.projectId.toString(),
                    c.environmentRef, c.userId, variables);
            if (!(sessions.authenticate(created.sessionKey()) instanceof RuntimeSessionService.AuthResult.Ok ok)) {
                error(c, "internal_error", "The new session could not be loaded.");
                return;
            }
            c.unbindSession();
            bind(c, created.sessionKey(), ok.principal());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("sessionKey", created.sessionKey());
            body.put("transcriptID", created.transcriptId().toString());
            body.put("turnID", UUID.randomUUID().toString());
            emit(c, "session.created", body);
        } catch (RuntimeException e) {
            fail(c, null, e);
        }
    }

    private void bind(RuntimeSocketConnection c, String sessionKey, RuntimeSessionPrincipal principal) {
        c.sessionKey = sessionKey;
        c.session = principal;
        c.handoffSubscription = handoffEvents.subscribe(principal.conversationId(), event -> {
            if (event.traces() == null) {
                return;
            }
            for (Map<String, Object> trace : event.traces()) {
                emitTrace(c, null, trace);
            }
        });
    }

    // ---------------------------------------------------------------------------------------------
    // action.send

    void actionSend(RuntimeSocketConnection c, JsonNode data) {
        String messageId = text(data, "messageID");
        if (!c.tryAcquireAction()) {
            rejected(c, messageId, "rate_limited", "Too many actions; at most " + actionsPerSecond + " per second.");
            return;
        }
        if (data == null || data.toString().getBytes(StandardCharsets.UTF_8).length > maxMessageBytes) {
            rejected(c, messageId, "message_too_large", "action.send is limited to " + maxMessageBytes + " bytes.");
            return;
        }
        c.enqueue(() -> runAction(c, messageId, data));
    }

    private void runAction(RuntimeSocketConnection c, String messageId, JsonNode data) {
        if (messageId == null || messageId.isBlank()) {
            rejected(c, messageId, "bad_request", "action.send needs a messageID.");
            return;
        }
        JsonNode action = data.path("action");
        if (!action.isObject()) {
            rejected(c, messageId, "bad_request", "action.send needs action: {type, payload}.");
            return;
        }
        String sessionKey = c.sessionKey;
        if (!c.started || sessionKey == null) {
            rejected(c, messageId, "session_required", "Start a session first (client.start, then session.create).");
            return;
        }
        if (!(sessions.authenticate(sessionKey) instanceof RuntimeSessionService.AuthResult.Ok ok)) {
            c.unbindSession();
            rejected(c, messageId, "session_not_found", "Session not found, expired or ended; create a new one.");
            return;
        }
        Prepared prepared;
        try {
            JsonNode payload = action.get("payload");
            prepared = interact.prepare(ok.principal(), new InteractRequest(text(action, "type"),
                    payload == null ? JsonNodeFactory.instance.nullNode() : payload, data.get("variables"), c.debug));
        } catch (RuntimeException e) {
            fail(c, messageId, e);
            return;
        }
        Map<String, Object> accepted = new LinkedHashMap<>();
        accepted.put("status", "accepted");
        accepted.put("messageID", messageId);
        emit(c, "action.status", accepted);

        c.inFlightAction = data;
        CountDownLatch done = new CountDownLatch(1);
        boolean completionEvents = c.completionEvents;
        try {
            Disposable turn = interact.stream(prepared)
                    .filter(trace -> completionEvents || !"completion".equals(trace.get("type")))
                    .subscribeOn(Schedulers.boundedElastic())
                    .doFinally(signal -> done.countDown())
                    .subscribe(
                            trace -> emitTrace(c, messageId, trace),
                            error -> {
                                log.warn("V4 socket turn failed: {}", error.toString());
                                emitTrace(c, messageId, Map.of("type", "debug", "payload",
                                        Map.of("type", "error", "message", "The agent turn failed.", "level", "error")));
                            });
            c.inFlightTurn = turn;
            if (!done.await(TURN_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                turn.dispose();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            c.inFlightTurn = null;
            c.inFlightAction = null;
            c.touch();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // session.ended (every end path: end action, replaced, timeout sweeper)

    @EventListener
    public void onSessionEnded(RuntimeSessionEndedEvent event) {
        for (RuntimeSocketConnection c : connections.values()) {
            if (event.sessionId().equals(c.sessionId())) {
                // Queued, so an `end` action's own traces go out first.
                c.enqueue(() -> {
                    if (event.sessionId().equals(c.sessionId())) {
                        c.unbindSession();
                        emit(c, "session.ended", Map.of("reason", event.reason()));
                    }
                });
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Idle / start timeouts

    void closeIdle() {
        long now = System.currentTimeMillis();
        for (RuntimeSocketConnection c : connections.values()) {
            try {
                if (!c.started && c.inFlightAction == null && now - c.connectedAt > startTimeout.toMillis()) {
                    error(c, "start_timeout", "No client.start received; closing.");
                    c.client.disconnect();
                } else if (c.inFlightAction == null && now - c.lastActivityAt > idleTimeout.toMillis()) {
                    error(c, "idle_timeout", "Socket idle for too long; closing.");
                    c.client.disconnect();
                }
            } catch (RuntimeException e) {
                log.debug("Closing idle V4 socket failed: {}", e.toString());
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Emit helpers

    private void emitTrace(RuntimeSocketConnection c, String messageId, Map<String, Object> trace) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messageID", messageId);
        body.put("trace", trace);
        emit(c, "action.trace", body);
    }

    private void rejected(RuntimeSocketConnection c, String messageId, String reason, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "rejected");
        body.put("messageID", messageId);
        body.put("reason", reason);
        body.put("message", message);
        emit(c, "action.status", body);
    }

    private void error(RuntimeSocketConnection c, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("error", message);
        emit(c, "error", body);
    }

    /** Maps a service exception like {@code GlobalExceptionHandler} does: rejected (action) or {@code error}. */
    private void fail(RuntimeSocketConnection c, String messageId, RuntimeException e) {
        String code;
        String message;
        if (e instanceof RuntimeApiException api) {
            code = api.errorCode();
            message = api.getMessage();
        } else if (e instanceof HandoffPort.HandoffNotConfiguredException) {
            code = "handoff_not_configured";
            message = e.getMessage() == null ? "No handoff integration is configured." : e.getMessage();
        } else if (e instanceof InvalidFieldException || e instanceof IllegalArgumentException) {
            code = "BAD_REQUEST";
            message = e.getMessage();
        } else {
            log.error("V4 socket request failed", e);
            code = "internal_error";
            message = "Something went wrong processing this request.";
        }
        if (messageId != null) {
            rejected(c, messageId, code, message);
        } else {
            error(c, code, message);
        }
    }

    private void emit(RuntimeSocketConnection c, String event, Object body) {
        if (c.closed && !"server.restart".equals(event)) {
            return;
        }
        try {
            // Serialized with the application's ObjectMapper (java.time etc.), sent as a JSON tree.
            c.client.sendEvent(event, objectMapper.valueToTree(body));
        } catch (RuntimeException e) {
            log.debug("V4 socket emit {} failed: {}", event, e.toString());
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() && !value.isNull() ? value.asText() : null;
    }

    /** Test hook: number of connected sockets. */
    int connectionCount() {
        return connections.size();
    }
}
