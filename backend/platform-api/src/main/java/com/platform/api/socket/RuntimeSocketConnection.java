package com.platform.api.socket;

import com.corundumstudio.socketio.SocketIOClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.apikey.RuntimeApiKeyPrincipal;
import com.platform.application.handoff.HandoffEventPublisher;
import com.platform.application.runtime.RuntimeSessionPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * Per-socket state of the V4 Socket.IO runtime ({@link RuntimeSocketServer}): what
 * {@code client.start} said, the bound session, the handoff subscription, the in-flight action
 * (replayed on {@code server.restart}) and the {@code action.send} rate limiter.
 *
 * <p>Every client event runs as a task on this socket's <b>serial queue</b> (one task at a time,
 * in arrival order, on a shared virtual-thread executor), so a turn never overlaps the next action
 * and a {@code session.ended} raised during a task is emitted after that task's traces.
 */
final class RuntimeSocketConnection {

    private static final Logger log = LoggerFactory.getLogger(RuntimeSocketConnection.class);

    final SocketIOClient client;
    final long connectedAt = System.currentTimeMillis();
    private final Executor executor;
    private final TokenBucket rateLimiter;

    private final Queue<Runnable> queue = new ArrayDeque<>();
    private boolean draining;

    volatile long lastActivityAt = System.currentTimeMillis();

    // client.start
    volatile boolean started;
    volatile String userId;
    volatile UUID projectId;
    volatile String environmentRef;
    volatile boolean completionEvents;
    volatile boolean debug;
    volatile RuntimeApiKeyPrincipal apiKey;

    // bound session
    volatile String sessionKey;
    volatile RuntimeSessionPrincipal session;
    volatile HandoffEventPublisher.Subscription handoffSubscription;

    // in-flight action.send
    volatile JsonNode inFlightAction;
    volatile Disposable inFlightTurn;
    volatile boolean closed;

    RuntimeSocketConnection(SocketIOClient client, Executor executor, double actionsPerSecond) {
        this.client = client;
        this.executor = executor;
        this.rateLimiter = new TokenBucket(actionsPerSecond);
    }

    void touch() {
        lastActivityAt = System.currentTimeMillis();
    }

    boolean tryAcquireAction() {
        return rateLimiter.tryAcquire();
    }

    UUID sessionId() {
        RuntimeSessionPrincipal current = session;
        return current == null ? null : current.sessionId();
    }

    /** Runs {@code task} after every task queued before it; never concurrently with them. */
    void enqueue(Runnable task) {
        synchronized (queue) {
            if (closed) {
                return;
            }
            queue.add(task);
            if (draining) {
                return;
            }
            draining = true;
        }
        executor.execute(this::drain);
    }

    private void drain() {
        while (true) {
            Runnable next;
            synchronized (queue) {
                next = queue.poll();
                if (next == null || closed) {
                    queue.clear();
                    draining = false;
                    return;
                }
            }
            try {
                next.run();
            } catch (RuntimeException e) {
                log.warn("V4 socket task failed for {}: {}", client.getSessionId(), e.toString(), e);
            }
        }
    }

    /** Unbinds the session (handoff subscription closed); the socket itself stays open. */
    void unbindSession() {
        HandoffEventPublisher.Subscription subscription = handoffSubscription;
        handoffSubscription = null;
        if (subscription != null) {
            try {
                subscription.close();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        session = null;
        sessionKey = null;
    }

    /** Disconnect cleanup: no further tasks, the running turn cancelled, subscriptions closed. */
    void close() {
        synchronized (queue) {
            closed = true;
            queue.clear();
        }
        Disposable turn = inFlightTurn;
        if (turn != null) {
            turn.dispose();
        }
        unbindSession();
    }

    /** {@code capacity = rate} tokens, refilled continuously at {@code rate} per second. */
    static final class TokenBucket {
        private final double rate;
        private double tokens;
        private long lastRefillNanos = System.nanoTime();

        TokenBucket(double rate) {
            this.rate = rate;
            this.tokens = rate;
        }

        synchronized boolean tryAcquire() {
            long now = System.nanoTime();
            tokens = Math.min(rate, tokens + (now - lastRefillNanos) / 1_000_000_000.0 * rate);
            lastRefillNanos = now;
            if (tokens >= 1) {
                tokens -= 1;
                return true;
            }
            return false;
        }
    }
}
