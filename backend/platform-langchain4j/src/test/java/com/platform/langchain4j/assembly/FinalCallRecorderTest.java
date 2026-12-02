package com.platform.langchain4j.assembly;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FinalCallRecorderTest {

    /** Records what reaches it and answers "ok". */
    private static final class Backend implements StreamingChatModel {
        final List<ChatRequest> received = new ArrayList<>();

        @Override
        public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
            received.add(request);
            handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("ok")).build());
        }
    }

    @Test
    void recordsTheLastRequestAndPassesEverythingThrough() {
        FinalCallRecorder recorder = new FinalCallRecorder();
        Backend backend = new Backend();
        StreamingChatModel wrapped = recorder.wrap(backend);
        ChatRequest first = ChatRequest.builder().messages(UserMessage.from("one")).build();
        ChatRequest second = ChatRequest.builder().messages(UserMessage.from("two"))
                .toolSpecifications(ToolSpecification.builder().name("lookup").build()).build();
        List<ChatResponse> responses = new ArrayList<>();
        StreamingChatResponseHandler handler = new StreamingChatResponseHandler() {
            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                responses.add(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
            }
        };

        wrapped.chat(first, handler);
        wrapped.chat(second, handler);

        assertThat(backend.received).containsExactly(first, second);
        assertThat(responses).hasSize(2);
        assertThat(recorder.lastRequest()).isSameAs(second);
        assertThat(recorder.model()).isSameAs(backend);
        ChatRequest portable = recorder.portableLastRequest();
        assertThat(portable.messages()).isEqualTo(second.messages());
        assertThat(portable.toolSpecifications()).isEqualTo(second.toolSpecifications());
        assertThat(portable.modelName()).isNull();
    }

    @Test
    void nothingRecordedBeforeTheFirstCall() {
        FinalCallRecorder recorder = new FinalCallRecorder();
        assertThat(recorder.lastRequest()).isNull();
        assertThat(recorder.portableLastRequest()).isNull();
    }
}
