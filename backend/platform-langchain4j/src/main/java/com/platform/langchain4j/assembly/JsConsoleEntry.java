package com.platform.langchain4j.assembly;

/**
 * One {@code console.log}/{@code .warn}/{@code .error} call made by a sandboxed JAVASCRIPT tool
 * during a single execution. {@code level} is one of {@code "log"}/{@code "warn"}/{@code "error"}.
 */
public record JsConsoleEntry(String level, String message, long timestampMs) {
}
