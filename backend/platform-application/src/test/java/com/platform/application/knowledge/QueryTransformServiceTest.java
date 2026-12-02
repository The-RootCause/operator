package com.platform.application.knowledge;

import com.platform.application.modelconfig.UtilityChatModelService;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.query.Metadata;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QueryTransformServiceTest {

    private final UtilityChatModelService models = mock(UtilityChatModelService.class);
    private final QueryTransformService service = new QueryTransformService(models);
    private final UUID env = UUID.randomUUID();

    private static ChatModel failing() {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                throw new IllegalStateException("provider down");
            }
        };
    }

    @Test
    void fallsBackToTheCheapestModelWhenTheNamedOneIsUnusable() {
        UUID named = UUID.randomUUID();
        when(models.chatModel(named, env)).thenReturn(Optional.empty());
        when(models.utilityChatModel(env)).thenReturn(Optional.of(new UtilityChatModelService.ResolvedChatModel(UUID.randomUUID(), "m", failing())));
        assertThat(service.contextualRewriter(env, named, null)).isPresent();
    }

    @Test
    void emptyWithoutAnyChatModel_andTheRewriterFailsOpen() {
        when(models.utilityChatModel(env)).thenReturn(Optional.empty());
        assertThat(service.contextualRewriter(env, null, 2)).isEmpty();

        when(models.utilityChatModel(env)).thenReturn(Optional.of(new UtilityChatModelService.ResolvedChatModel(UUID.randomUUID(), "m", failing())));
        var rewriter = service.contextualRewriter(env, null, 2).orElseThrow();
        Query q = Query.from("and the price?", Metadata.from(UserMessage.from("and the price?"), "c",
                List.of(UserMessage.from("tell me about plan B"), AiMessage.from("Plan B has extras."))));
        assertThat(rewriter.transform(q)).extracting(Query::text).containsExactly("and the price?");
    }
}
