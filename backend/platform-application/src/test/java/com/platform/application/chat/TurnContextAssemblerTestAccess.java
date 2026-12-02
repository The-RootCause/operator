package com.platform.application.chat;

import com.platform.application.knowledge.QueryTransformService;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.runtime.RetrievalRuntimeOptions;

/** Test-only access to {@link TurnContextAssembler}'s package-private helpers from other test packages. */
public final class TurnContextAssemblerTestAccess {

    private TurnContextAssemblerTestAccess() {
    }

    public static AssemblyRequest withAgentQueryTransform(AssemblyRequest request, RetrievalRuntimeOptions options,
                                                          boolean directTool, boolean retrieves,
                                                          QueryTransformService transforms) {
        return TurnContextAssembler.withAgentQueryTransform(request, options, directTool, retrieves, transforms);
    }
}
