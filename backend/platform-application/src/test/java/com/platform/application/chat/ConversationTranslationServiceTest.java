package com.platform.application.chat;

import com.platform.application.config.TranslationProperties;
import com.platform.application.integration.ConflictException;
import com.platform.application.modelconfig.UtilityChatModelService;
import com.platform.application.runtime.RuntimeApiException;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.MessageTranslationEntity;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.MessageTranslationRepository;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Translate endpoint: cache per message + target language, cheapest model, unchanged detection. */
class ConversationTranslationServiceTest {

    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationMessageRepository messages = mock(ConversationMessageRepository.class);
    private final MessageTranslationRepository translations = mock(MessageTranslationRepository.class);
    private final UtilityChatModelService models = mock(UtilityChatModelService.class);
    private final ConversationTranslationService service = new ConversationTranslationService(conversations, messages, translations, models, new TranslationProperties(Duration.ofSeconds(5)));

    private final UUID conversationId = UUID.randomUUID();
    private final UUID environmentId = UUID.randomUUID();
    private final UUID modelConfigId = UUID.randomUUID();
    private final List<MessageTranslationEntity> stored = new ArrayList<>();
    private final AtomicInteger calls = new AtomicInteger();

    private ConversationMessageEntity message(String content) {
        ConversationMessageEntity m = ConversationMessageEntity.builder().id(UUID.randomUUID()).conversationId(conversationId)
                .role("user").content(content).createdAt(Instant.now()).build();
        when(messages.findAllById(any())).thenAnswer(inv -> {
            List<UUID> ids = new ArrayList<>();
            ((Iterable<UUID>) inv.getArgument(0)).forEach(ids::add);
            return all.stream().filter(x -> ids.contains(x.getId())).toList();
        });
        all.add(m);
        return m;
    }

    private final List<ConversationMessageEntity> all = new ArrayList<>();

    private ChatModel model(String answer) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                calls.incrementAndGet();
                return ChatResponse.builder().aiMessage(AiMessage.from(answer)).build();
            }
        };
    }

    @BeforeEach
    void setUp() {
        ConversationEntity conversation = new ConversationEntity();
        conversation.setId(conversationId);
        conversation.setEnvironmentId(environmentId);
        when(conversations.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(translations.findByMessageIdInAndTargetLanguage(anyCollection(), eq("en")))
                .thenAnswer(inv -> stored.stream().filter(t -> ((java.util.Collection<?>) inv.getArgument(0)).contains(t.getMessageId())).toList());
        when(translations.save(any())).thenAnswer(inv -> {
            MessageTranslationEntity t = inv.getArgument(0);
            stored.removeIf(x -> x.getMessageId().equals(t.getMessageId()));
            stored.add(t);
            return t;
        });
    }

    private void cheapestModelAnswers(String answer) {
        when(models.utilityChatModel(environmentId))
                .thenReturn(Optional.of(new UtilityChatModelService.ResolvedChatModel(modelConfigId, "small-model", model(answer))));
    }

    @Test
    void translatesOnceThenServesFromTheCache() {
        cheapestModelAnswers("{\"sourceLanguage\": \"de\", \"translation\": \"Where is my order?\"}");
        ConversationMessageEntity m = message("Wo ist meine Bestellung?");
        var request = new ConversationTranslationService.TranslateRequest(List.of(m.getId()), null);

        var first = service.translate(conversationId, request);
        assertThat(first.targetLanguage()).isEqualTo("en");
        assertThat(first.translations()).singleElement().satisfies(t -> {
            assertThat(t.text()).isEqualTo("Where is my order?");
            assertThat(t.sourceLanguage()).isEqualTo("de");
            assertThat(t.unchanged()).isFalse();
            assertThat(t.cached()).isFalse();
        });
        assertThat(stored).singleElement().satisfies(row -> {
            assertThat(row.getModelConfigId()).isEqualTo(modelConfigId);
            assertThat(row.getContentSha256()).isEqualTo(ConversationTranslationService.sha256("Wo ist meine Bestellung?"));
        });

        var second = service.translate(conversationId, request);
        assertThat(second.translations().get(0).cached()).isTrue();
        assertThat(second.translations().get(0).text()).isEqualTo("Where is my order?");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void anEditedMessageIsTranslatedAgain() {
        cheapestModelAnswers("{\"sourceLanguage\": \"fr\", \"translation\": \"Hello\"}");
        ConversationMessageEntity m = message("Bonjour");
        var request = new ConversationTranslationService.TranslateRequest(List.of(m.getId()), "en");
        service.translate(conversationId, request);
        m.setContent("Bonsoir");
        var again = service.translate(conversationId, request);
        assertThat(again.translations().get(0).cached()).isFalse();
        assertThat(calls.get()).isEqualTo(2);
        assertThat(stored).hasSize(1);
    }

    @Test
    void alreadyInTheTargetLanguageIsUnchangedAndKeepsTheOriginalText() {
        cheapestModelAnswers("{\"sourceLanguage\": \"en-US\", \"translation\": \"Hi there!!\"}");
        ConversationMessageEntity m = message("Hi there");
        var result = service.translate(conversationId, new ConversationTranslationService.TranslateRequest(List.of(m.getId()), "en"));
        assertThat(result.translations().get(0).unchanged()).isTrue();
        assertThat(result.translations().get(0).text()).isEqualTo("Hi there");
    }

    @Test
    void plainTextAnswersAreTheTranslation() {
        assertThat(ConversationTranslationService.parse("```\nGood morning\n```").orElseThrow().text()).isEqualTo("```\nGood morning\n```");
        assertThat(ConversationTranslationService.parse("Good morning").orElseThrow().text()).isEqualTo("Good morning");
        assertThat(ConversationTranslationService.parse("  ")).isEmpty();
    }

    @Test
    void noChatModelIsA409AndNothingIsCached() {
        when(models.utilityChatModel(environmentId)).thenReturn(Optional.empty());
        ConversationMessageEntity m = message("Hola");
        assertThatThrownBy(() -> service.translate(conversationId,
                new ConversationTranslationService.TranslateRequest(List.of(m.getId()), "en")))
                .isInstanceOf(ConflictException.class);
        verify(translations, never()).save(any());
    }

    @Test
    void aHungModelTimesOutAsA502AndNothingIsCached() {
        java.util.concurrent.CountDownLatch interrupted = new java.util.concurrent.CountDownLatch(1);
        ChatModel hung = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                }
                return ChatResponse.builder().aiMessage(AiMessage.from("too late")).build();
            }
        };
        when(models.utilityChatModel(environmentId))
                .thenReturn(Optional.of(new UtilityChatModelService.ResolvedChatModel(modelConfigId, "hung-model", hung)));
        var bounded = new ConversationTranslationService(conversations, messages, translations, models, new TranslationProperties(Duration.ofMillis(200)));
        ConversationMessageEntity m = message("Hola");

        long started = System.nanoTime();
        assertThatThrownBy(() -> bounded.translate(conversationId,
                new ConversationTranslationService.TranslateRequest(List.of(m.getId()), "en")))
                .isInstanceOfSatisfying(RuntimeApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e.errorCode()).isEqualTo("TRANSLATION_FAILED");
                });
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        verify(translations, never()).save(any());
        assertThat(interrupted.getCount()).as("the hung call is interrupted").isZero();
    }

    @Test
    void aFailingModelIsA502() {
        ChatModel failing = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                throw new IllegalStateException("connection refused");
            }
        };
        when(models.utilityChatModel(environmentId))
                .thenReturn(Optional.of(new UtilityChatModelService.ResolvedChatModel(modelConfigId, "down-model", failing)));
        ConversationMessageEntity m = message("Hola");
        assertThatThrownBy(() -> service.translate(conversationId,
                new ConversationTranslationService.TranslateRequest(List.of(m.getId()), "en")))
                .isInstanceOfSatisfying(RuntimeApiException.class, e -> assertThat(e.status()).isEqualTo(502));
    }

    @Test
    void validatesIdsAndLanguage() {
        ConversationMessageEntity m = message("Hola");
        assertThatThrownBy(() -> service.translate(conversationId, new ConversationTranslationService.TranslateRequest(List.of(), "en")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.translate(conversationId,
                new ConversationTranslationService.TranslateRequest(List.of(UUID.randomUUID()), "en")))
                .hasMessageContaining("not a message of this conversation");
        assertThatThrownBy(() -> service.translate(conversationId,
                new ConversationTranslationService.TranslateRequest(List.of(m.getId()), "english please")))
                .hasMessageContaining("targetLanguage");
        assertThat(ConversationTranslationService.normalizeLanguage("pt-br")).isEqualTo("pt-BR");
    }
}
