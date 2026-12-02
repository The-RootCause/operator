package com.platform.langchain4j.util;

import javax.net.ssl.SSLException;
import java.io.EOFException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.util.Optional;

/**
 * Friendly text for transport-level failures. These exceptions usually carry no message, so
 * callers used to fall back to the bare class name, and the wizard showed "ClosedChannelException".
 * Walks the cause chain because SDKs wrap them (often with the cause's {@code toString()} as the
 * wrapper's only message).
 */
public final class NetworkErrors {

    /** Last resort for an exception with no message and no known type: never a class name. */
    public static final String UNKNOWN = "The request failed without an error message. Check the server logs for details.";

    private NetworkErrors() {
    }

    public static Optional<String> describe(Throwable error) {
        int depth = 0;
        for (Throwable t = error; t != null && depth < 16; t = t.getCause() == t ? null : t.getCause(), depth++) {
            String text = describeOne(t);
            if (text != null) {
                return Optional.of(text);
            }
        }
        return Optional.empty();
    }

    /** {@link #describe}, else the exception's own message, else {@link #UNKNOWN}. */
    public static String describeOrMessage(Throwable error) {
        return describe(error).orElseGet(() -> {
            String m = error.getMessage();
            return m == null || m.isBlank() || looksLikeClassName(m) ? UNKNOWN : m;
        });
    }

    /** True for a bare (qualified or simple) exception class name, e.g. {@code java.io.EOFException}. */
    public static boolean looksLikeClassName(String text) {
        String s = text.trim();
        return s.matches("([a-z][a-z0-9_]*\\.)*[A-Z][A-Za-z0-9_$]*(Exception|Error)");
    }

    private static String describeOne(Throwable t) {
        if (t instanceof ClosedChannelException) {
            return "The connection was closed before the server answered. Is the server running, and is the URL right?";
        }
        if (t instanceof EOFException) {
            return "The server closed the connection without answering. Check the URL and port.";
        }
        if (t instanceof UnknownHostException) {
            return "Couldn't find the host" + hostSuffix(t) + ". Check the URL.";
        }
        if (t instanceof ConnectException || t instanceof NoRouteToHostException) {
            return "Couldn't connect to the server. Is it running and reachable from the platform?";
        }
        if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
            return "Timed out waiting for the server.";
        }
        if (t instanceof SSLException) {
            return "The secure (TLS) connection failed. Check http vs https in the URL and the server's certificate.";
        }
        if (t instanceof SocketException) {
            return "The connection was reset by the server.";
        }
        return null;
    }

    private static String hostSuffix(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isBlank() || m.contains(" ") ? "" : " " + m.trim();
    }
}
