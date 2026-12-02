package com.platform.langchain4j.assembly;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;

import java.util.Map;

/**
 * Platform built-in tools (not user-authored {@code Tool} rows, not {@code delegate_to_*}) that
 * {@link AgentAssemblerImpl} adds to an assembly, after granted and delegation tools. Implemented in
 * {@code platform-application} (which can see Postgres), e.g. {@code request_human_handoff}.
 * Every {@code BuiltinToolProvider} bean is consulted per assembly; return an empty map to offer
 * nothing (wrong agent, no conversation, a delegated subagent turn, ...).
 */
public interface BuiltinToolProvider {

    Map<ToolSpecification, ToolExecutor> toolsFor(AssemblyRequest request);
}
