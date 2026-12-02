package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.client.transport.http.StreamableHttpMcpTransport;
import dev.langchain4j.service.tool.ToolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dispatches an {@code MCP_SERVER}-kind {@link Tool} call against a remote MCP server, using
 * LangChain4j's {@link McpClient}/{@link DefaultMcpClient} (the actual classes available on the
 * {@code langchain4j-mcp:1.20.0-beta30} classpath — {@code McpToolProvider}, mentioned as an
 * alternative in the original spec, doesn't exist in this jar; {@code McpClient.executeTool}
 * dispatches a single call directly, which is all a {@code ToolExecutor} needs).
 *
 * <p><b>Binding convention</b>: {@code implementationBinding} carries {@code url} (required, an
 * HTTP endpoint — the only transport {@code StreamableHttpMcpTransport} in this jar supports;
 * stdio-based MCP servers would need {@code StdioMcpTransport} and a different binding shape, not
 * implemented here) and optional {@code mcpToolName} (the tool name as known to the MCP server,
 * defaulting to {@code tool.slug()} if omitted).
 *
 * <p><b>Simplification</b>: a fresh {@link McpClient} (and MCP session handshake) is created and
 * torn down for every single tool call rather than pooling/reusing a persistent client per server.
 * That's correct but inefficient; a follow-up pass should cache clients per {@code (tool, session)}
 * or per server URL.
 */
class McpToolExecutor implements ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(McpToolExecutor.class);

    private final Tool tool;

    McpToolExecutor(Tool tool) {
        this.tool = tool;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        JsonNode binding = tool.implementationBinding();
        if (binding == null || !binding.hasNonNull("url")) {
            return "Error: MCP tool '" + tool.slug() + "' has no 'url' in implementationBinding";
        }
        String url = binding.get("url").asText();
        String mcpToolName = binding.hasNonNull("mcpToolName") ? binding.get("mcpToolName").asText() : tool.slug();

        McpTransport transport = new StreamableHttpMcpTransport.Builder().url(url).build();
        try (McpClient mcpClient = new DefaultMcpClient.Builder()
                .transport(transport)
                .clientName("platform-langchain4j")
                .clientVersion("0.1.0")
                .build()) {
            ToolExecutionRequest downstreamRequest = ToolExecutionRequest.builder()
                    .id(request.id())
                    .name(mcpToolName)
                    .arguments(request.arguments())
                    .build();
            // McpClient.executeTool now returns a ToolExecutionResult (was a plain String) —
            // resultText() carries the same text content this executor previously returned as-is.
            return mcpClient.executeTool(downstreamRequest).resultText();
        } catch (Exception e) {
            // Don't relay e.getMessage() verbatim: a remote MCP server's error text is
            // untrusted/third-party content and can carry internal detail — see ToolExecutionErrors.
            return ToolExecutionErrors.sanitize(log, "MCP", tool.slug(), e);
        }
    }
}
