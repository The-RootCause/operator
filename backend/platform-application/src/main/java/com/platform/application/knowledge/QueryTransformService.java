package com.platform.application.knowledge;

import com.platform.application.modelconfig.UtilityChatModelService;
import com.platform.langchain4j.retrieval.ContextualQueryTransformer;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Builds the contextual query rewriter ({@link ContextualQueryTransformer}) for retrieval: the latest
 * user message plus recent turns → one standalone search query, on a cheap chat model. This is the
 * reusable building block for the agent-level {@code runtime.retrieval.queryTransform} option; the
 * caller (the agent runtime) decides when to use it and plugs the returned transformer into the
 * retrieval augmentor in place of the default {@code CompressingQueryTransformer}.
 *
 * <p>Model: {@code modelConfigId} when given and usable in the environment, else the project's
 * utility chat model (explicit project setting, else the cheapest non-reasoning chat model;
 * {@link UtilityChatModelService#utilityChatModel}). Empty when no chat model
 * is usable — callers keep their existing transformer. The transformer itself fails open (original
 * query) on any model error.
 */
@Service
public class QueryTransformService {

    public static final int DEFAULT_MAX_TURNS = 3;

    private final UtilityChatModelService utilityChatModels;

    public QueryTransformService(UtilityChatModelService utilityChatModels) {
        this.utilityChatModels = utilityChatModels;
    }

    public Optional<QueryTransformer> contextualRewriter(UUID environmentId, UUID modelConfigId, Integer maxTurns) {
        Optional<UtilityChatModelService.ResolvedChatModel> model = modelConfigId != null
                ? utilityChatModels.chatModel(modelConfigId, environmentId)
                : Optional.empty();
        if (model.isEmpty()) {
            model = utilityChatModels.utilityChatModel(environmentId);
        }
        int turns = maxTurns == null || maxTurns < 1 ? DEFAULT_MAX_TURNS : Math.min(maxTurns, 20);
        return model.map(m -> new ContextualQueryTransformer(m.model(), turns));
    }
}
