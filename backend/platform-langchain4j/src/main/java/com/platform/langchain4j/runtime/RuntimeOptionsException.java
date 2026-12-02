package com.platform.langchain4j.runtime;

/**
 * A runtime-options validation failure tied to one path inside the {@code runtime} object (e.g.
 * {@code directTool.message.cases}). {@code platform-application} turns it into a 400 with
 * {@code field: "runtime.<path>"}.
 */
public class RuntimeOptionsException extends IllegalArgumentException {

    private final String path;

    public RuntimeOptionsException(String path, String message) {
        super(path == null || path.isEmpty() ? message : "runtime." + path + ": " + message);
        this.path = path == null ? "" : path;
    }

    /** Path inside the runtime object ({@code ""} for the root). */
    public String path() {
        return path;
    }

    /** The bare message, without the path prefix. */
    public String detail() {
        String full = getMessage();
        int i = full.indexOf(": ");
        return path.isEmpty() || i < 0 ? full : full.substring(i + 2);
    }
}
