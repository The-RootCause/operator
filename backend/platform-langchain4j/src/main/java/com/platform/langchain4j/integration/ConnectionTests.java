package com.platform.langchain4j.integration;

import com.platform.domain.integration.ConnectionTestResult;
import com.platform.langchain4j.util.NetworkErrors;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.HttpException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Shared hard-timeout runner + exception → clean message mapping for connection tests. The
 * message never contains a raw exception message that could carry a credential (only status codes,
 * hostnames the user typed themselves, and short provider error bodies).
 */
public final class ConnectionTests {

    public static final Duration TIMEOUT = Duration.ofSeconds(10);
    /** Client-level timeouts are set a bit below the hard timeout so the client's own error usually wins. */
    public static final Duration CLIENT_TIMEOUT = Duration.ofSeconds(8);

    private static final Logger log = LoggerFactory.getLogger(ConnectionTests.class);
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "integration-connection-test");
        t.setDaemon(true);
        return t;
    });

    private ConnectionTests() {
    }

    /** Body returns the success result (or a failure it built itself); thrown exceptions are mapped by {@link #describe}. */
    public static ConnectionTestResult run(String providerLabel, Callable<ConnectionTestResult> body) {
        return run(providerLabel, body, TIMEOUT);
    }

    static ConnectionTestResult run(String providerLabel, Callable<ConnectionTestResult> body, Duration timeout) {
        long start = System.nanoTime();
        Future<ConnectionTestResult> future = EXECUTOR.submit(() -> {
            ConnectionTestResult r = body.call();
            return new ConnectionTestResult(r.ok(), elapsedMs(start), r.message(), r.details());
        });
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return ConnectionTestResult.failure(elapsedMs(start),
                    "Timed out after " + timeout.toSeconds() + "s — " + providerLabel + " did not respond", Map.of());
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            log.info("{} connection test failed: {}", providerLabel, cause.toString());
            return ConnectionTestResult.failure(elapsedMs(start), describe(providerLabel, cause),
                    Map.of("error", cause.getClass().getSimpleName()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ConnectionTestResult.failure(elapsedMs(start), "Interrupted", Map.of());
        }
    }

    static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /** Maps the usual failure shapes (HTTP status, gRPC status, DNS, refused, timeout) to one clean sentence. */
    public static String describe(String providerLabel, Throwable error) {
        Integer status = httpStatus(error);
        if (status != null) {
            return switch (status) {
                case 401 -> "401 Unauthorized — check the API key";
                case 403 -> "403 Forbidden — the API key lacks access to this resource";
                case 404 -> "404 Not Found — check the URL / model name";
                case 429 -> "429 Too Many Requests — rate limited by " + providerLabel;
                default -> "HTTP " + status + " from " + providerLabel + shortBody(error);
            };
        }
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof AuthenticationException) {
                return "401 Unauthorized — check the API key";
            }
            if (t instanceof IllegalArgumentException iae && t == error) {
                return iae.getMessage();
            }
            if (t instanceof IllegalStateException ise && t == error && ise.getMessage() != null && ise.getMessage().contains(" — ")) {
                return ise.getMessage();
            }
            if (t instanceof UnknownHostException) {
                return "Unknown host" + (t.getMessage() == null ? "" : " '" + t.getMessage() + "'") + " — check the URL";
            }
            if (t instanceof ConnectException) {
                return "Connection refused — is " + providerLabel + " running and reachable at that URL/port?";
            }
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException
                    || t instanceof dev.langchain4j.exception.TimeoutException) {
                return "Timed out — " + providerLabel + " did not respond";
            }
            String grpc = grpcStatus(t);
            if (grpc != null) {
                return switch (grpc) {
                    case "UNAUTHENTICATED" -> "401 Unauthorized — check the API key";
                    case "PERMISSION_DENIED" -> "403 Forbidden — the API key lacks access";
                    case "UNAVAILABLE" -> "Cannot reach " + providerLabel + " — check host and gRPC port (Qdrant: 6334)";
                    case "DEADLINE_EXCEEDED" -> "Timed out — " + providerLabel + " did not respond";
                    default -> capitalize(providerLabel) + " error: " + grpc;
                };
            }
            if (t instanceof SQLException sql) {
                return sqlMessage(sql);
            }
        }
        for (Throwable t = error; t != null; t = t.getCause()) {
            String type = t.getClass().getSimpleName();
            if (type.contains("Authoriz") || type.contains("Unauthori") || type.contains("Authenticat")) {
                return "401 Unauthorized — check the API key";
            }
            if (type.contains("Forbidden") || type.contains("PermissionDenied")) {
                return "403 Forbidden — the credential lacks access to this resource";
            }
            if (type.equals("MongoTimeoutException") || type.equals("MongoSocketOpenException")) {
                return "Cannot reach " + providerLabel + " — check the connection string and network access";
            }
            if (type.contains("NotFound")) {
                return "404 Not Found — " + shortMessage(t, providerLabel);
            }
            if (type.contains("Timeout")) {
                return "Timed out — " + providerLabel + " did not respond";
            }
        }
        return capitalize(providerLabel) + ": " + shortMessage(rootCause(error), providerLabel);
    }

    private static Throwable rootCause(Throwable error) {
        Throwable t = error;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() == null || t.getMessage().isBlank() ? error : t;
    }

    /**
     * First line of an exception message, ≤ 160 chars, with credentials in URLs masked
     * ({@code scheme://user:pass@} → {@code scheme://***@}) and long token-like strings cut.
     */
    private static String capitalize(String s) {
        return s == null || s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static String shortMessage(Throwable t, String providerLabel) {
        String m = t.getMessage();
        if (m == null || m.isBlank() || NetworkErrors.looksLikeClassName(m)) {
            return NetworkErrors.describeOrMessage(t);
        }
        String line = m.lines().findFirst().orElse(m).trim();
        line = line.replaceAll("://[^/@\\s]+@", "://***@")
                .replaceAll("(?i)(api[-_ ]?key|token|password|secret)[=:]\\s*\\S+", "$1=***")
                .replaceAll("[A-Za-z0-9_\\-]{32,}", "***");
        return line.length() > 160 ? line.substring(0, 157) + "…" : line;
    }

    /** Short code for a test-matrix cell: "401", "403", "404", "timeout", "unreachable", "auth", or "error". */
    public static String code(Throwable error) {
        Integer status = httpStatus(error);
        if (status != null) {
            return String.valueOf(status);
        }
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof AuthenticationException) {
                return "401";
            }
            String grpc = grpcStatus(t);
            if (grpc != null) {
                return switch (grpc) {
                    case "UNAUTHENTICATED" -> "401";
                    case "PERMISSION_DENIED" -> "403";
                    case "NOT_FOUND" -> "404";
                    case "DEADLINE_EXCEEDED" -> "timeout";
                    case "UNAVAILABLE" -> "unreachable";
                    default -> grpc.toLowerCase(Locale.ROOT);
                };
            }
            if (t instanceof UnknownHostException || t instanceof ConnectException) {
                return "unreachable";
            }
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException
                    || t instanceof dev.langchain4j.exception.TimeoutException || t instanceof TimeoutException) {
                return "timeout";
            }
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                String state = sql.getSQLState();
                if (state.startsWith("28")) {
                    return "auth";
                }
                if (state.startsWith("08")) {
                    return "unreachable";
                }
                if (state.equals("42501")) {
                    return "403";
                }
            }
        }
        return "error";
    }

    private static String sqlMessage(SQLException sql) {
        String state = sql.getSQLState() == null ? "" : sql.getSQLState();
        if (state.equals("28P01") || state.equals("28000")) {
            return "Authentication failed — check the user and password";
        }
        if (state.equals("3D000")) {
            return "Database does not exist";
        }
        if (state.startsWith("08")) {
            return "Cannot connect to Postgres — check host and port";
        }
        if (state.equals("42501")) {
            return "Permission denied — the database user can't do this (needs CREATE on the schema)";
        }
        return "Postgres error (SQLSTATE " + state + ")";
    }

    private static Integer httpStatus(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof HttpException http) {
                return http.statusCode();
            }
        }
        return null;
    }

    private static String shortBody(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof HttpException http && http.getMessage() != null && !http.getMessage().isBlank()) {
                String body = http.getMessage().replaceAll("\\s+", " ");
                return ": " + (body.length() > 160 ? body.substring(0, 160) + "…" : body);
            }
        }
        return "";
    }

    /** io.grpc.StatusRuntimeException without a compile-time grpc dependency in this class. */
    private static String grpcStatus(Throwable t) {
        if (!t.getClass().getName().equals("io.grpc.StatusRuntimeException")) {
            return null;
        }
        String message = t.getMessage() == null ? "" : t.getMessage();
        int colon = message.indexOf(':');
        return colon > 0 ? message.substring(0, colon) : message;
    }
}
