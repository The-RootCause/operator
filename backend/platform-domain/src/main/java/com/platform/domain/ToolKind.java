package com.platform.domain;

/** How a {@link Tool}'s invocation is actually implemented. */
public enum ToolKind {
    HTTP,
    MCP_SERVER,
    JAVA_BEAN,
    LANGCHAIN4J_BUILTIN,
    /**
     * A sandboxed JavaScript tool: {@code implementationBinding} is {@code {"code": "<js source>"}}.
     * Executed via GraalVM's Polyglot API in a locked-down {@code Context} (no host/filesystem/
     * network/process access beyond the {@code input}/{@code state}/{@code vars}/{@code console}
     * globals explicitly injected) — see
     * {@code com.platform.langchain4j.assembly.JsSandboxToolExecutor}'s javadoc for the exact
     * sandbox configuration and the script's calling convention.
     */
    JAVASCRIPT
}
