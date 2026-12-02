package com.platform.langchain4j.retrieval;

import com.platform.langchain4j.observability.TracingQueryTransformer;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.AugmentationRequest;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Metadata;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code runtime.retrieval.queryTransform} in the augmentor: the agent's transformer replaces the
 * default compressing one (the turn model is never asked to compress), retrievers search with the
 * rewritten query, and a failing rewrite (wrapped in {@link TracingQueryTransformer}) fails open.
 */
class AgentQueryTransformAugmentorTest {

    private final List<String> searched = new CopyOnWriteArrayList<>();
    private final ContentRetriever retriever = query -> {
        searched.add(query.text());
        return List.of(Content.from("chunk about " + query.text()));
    };

    private static ChatModel replying(String text, AtomicInteger calls) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                calls.incrementAndGet();
                return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
            }
        };
    }

    private void augment(RetrievalAugmentor augmentor) {
        UserMessage latest = UserMessage.from("and the price?");
        augmentor.augment(new AugmentationRequest(latest, Metadata.from(latest, "c1",
                List.of(UserMessage.from("tell me about the premium plan"), AiMessage.from("It includes support."), latest))));
    }

    @Test
    void agentTransformerReplacesTheCompressingOne() {
        AtomicInteger turnModelCalls = new AtomicInteger();
        AtomicInteger rewriteCalls = new AtomicInteger();
        ContextualQueryTransformer rewrite = new ContextualQueryTransformer(replying("premium plan price", rewriteCalls), 3);

        augment(new RetrievalAugmentorFactoryImpl().create(List.of(retriever),
                replying("compressed", turnModelCalls), new TracingQueryTransformer(rewrite, null, null)));

        assertThat(searched).containsExactly("premium plan price");
        assertThat(rewriteCalls).hasValue(1);
        assertThat(turnModelCalls).hasValue(0);
    }

    @Test
    void nullTransformerKeepsTheDefault() {
        AtomicInteger turnModelCalls = new AtomicInteger();
        augment(new RetrievalAugmentorFactoryImpl().create(List.of(retriever), replying("compressed", turnModelCalls), null));
        assertThat(searched).containsExactly("compressed");
        assertThat(turnModelCalls).hasValue(1);
    }

    @Test
    void aThrowingRewriteFailsOpenToTheOriginalQuery() {
        TracingQueryTransformer failing = new TracingQueryTransformer(query -> {
            throw new IllegalStateException("rewrite model down");
        }, null, null);
        assertThat(failing.transform(Query.from("and the price?"))).extracting(Query::text).containsExactly("and the price?");

        augment(new RetrievalAugmentorFactoryImpl().create(List.of(retriever), null, failing));
        assertThat(searched).containsExactly("and the price?");
    }
}
