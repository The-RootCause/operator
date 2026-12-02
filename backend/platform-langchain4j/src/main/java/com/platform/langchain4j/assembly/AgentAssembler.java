package com.platform.langchain4j.assembly;

/**
 * Assembles an {@link com.platform.domain.Agent}'s tools, knowledge bases, subagent edges, and
 * model config into a live LangChain4j {@code AiServices} proxy for one chat turn.
 */
public interface AgentAssembler {

    Assistant assemble(AssemblyRequest request);

    /**
     * {@link #assemble(AssemblyRequest)}, with every request the assistant sends to its streaming
     * model recorded into {@code recorder} (null = no recording), so the final model call of a turn
     * can be re-sent on its own. Implementations that can't record fall back to plain assembly.
     */
    default Assistant assemble(AssemblyRequest request, FinalCallRecorder recorder) {
        return assemble(request);
    }
}
