package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * {@code POST /api/v1/conversations/{id}/translate} (docs/transcript-translation.md): translates
 * transcript messages for the reader on the project's utility chat model
 * ({@link UtilityChatModelService#utilityChatModel}), cached per message + target language in
 * {@code message_translations} (keyed on the message text's SHA-256, so an edited message is
 * re-translated). The transcript UI asks lazily, one visible message at a time.
 *
 * <p>The model answers {@code {"sourceLanguage": "de", "translation": "..."}}; an answer that isn't
 * that JSON is taken as the translation itself. A message already in the target language comes back
 * {@code unchanged: true} with its original text (the UI then shows no "Show original" flip).
 *
 * <p>Errors: 409 {@code NO_CHAT_MODEL} when the project has no usable chat model; 502
 * {@code TRANSLATION_FAILED} when the model call throws, returns nothing, or doesn't answer within
 * {@code platform.translation.timeout} (default 30s). The call runs on a virtual thread and is
 * interrupted at the deadline, so a hung model can't hold the request open; the transcript UI trips
 * its per-conversation "translation unavailable" state on either error.
 */
@Service
public class ConversationTranslationService {

    private static final Logger log = LoggerFactory.getLogger(ConversationTranslationService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final int MAX_MESSAGES = 20;
    static final int MAX_CHARS = 8000;
    private static final Pattern LANGUAGE_TAG = Pattern.compile("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})?$");
    private static final Pattern JSON_OBJECT = Pattern.compile("\\{[\\s\\S]*}");

    static final String SYSTEM_PROMPT = """
            You translate chat transcript messages for a support reviewer. Translate the message into \
            %s, keeping meaning, tone, formatting, names, numbers, URLs and code unchanged. Reply with \
            JSON only: {"sourceLanguage": "<BCP 47 code of the original>", "translation": "<text>"}. \
            If the message already is in %s, return it unchanged as the translation.""";

    public record TranslateRequest(List<UUID> messageIds, String targetLanguage) {
    }

    /**
     * @param sourceLanguage detected language of the original (may be null)
     * @param unchanged      the original already was in the target language
     * @param cached         served from {@code message_translations}
     */
    public record MessageTranslation(UUID messageId, String text, String sourceLanguage, boolean unchanged, boolean cached) {
    }

    public record TranslateResponse(String targetLanguage, List<MessageTranslation> translations) {
    }

    /** What one model call produced. */
    record Translated(String text, String sourceLanguage) {
    }

    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository messageRepository;
    private final MessageTranslationRepository translationRepository;
    private final UtilityChatModelService utilityChatModels;
    /** Upper bound for one model call; past it the call is interrupted and the request answers 502. */
    private final Duration timeout;
    /** Runs the blocking model call so it can be bounded by {@link #timeout}. */
    private final ExecutorService modelExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public ConversationTranslationService(ConversationRepository conversationRepository,
                                          ConversationMessageRepository messageRepository,
                                          MessageTranslationRepository translationRepository,
                                          UtilityChatModelService utilityChatModels,
                                          TranslationProperties properties) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.translationRepository = translationRepository;
        this.utilityChatModels = utilityChatModels;
        Duration timeout = properties.timeout();
        this.timeout = timeout == null || timeout.isZero() || timeout.isNegative() ? Duration.ofSeconds(30) : timeout;
    }

    @PreDestroy
    void shutdown() {
        modelExecutor.shutdownNow();
    }

    public TranslateResponse translate(UUID conversationId, TranslateRequest request) {
        String target = normalizeLanguage(request == null ? null : request.targetLanguage());
        List<UUID> ids = request == null || request.messageIds() == null ? List.of()
                : new ArrayList<>(new LinkedHashSet<>(request.messageIds()));
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("messageIds is required: one or more message ids of this conversation");
        }
        if (ids.size() > MAX_MESSAGES) {
            throw new IllegalArgumentException("messageIds: at most " + MAX_MESSAGES + " messages per request");
        }
        ConversationEntity conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found"));
        Map<UUID, ConversationMessageEntity> messages = messageRepository.findAllById(ids).stream()
                .filter(m -> conversationId.equals(m.getConversationId()))
                .collect(Collectors.toMap(ConversationMessageEntity::getId, Function.identity()));
        for (UUID id : ids) {
            if (!messages.containsKey(id)) {
                throw new IllegalArgumentException("messageIds: " + id + " is not a message of this conversation");
            }
        }
        Map<UUID, MessageTranslationEntity> cache = translationRepository.findByMessageIdInAndTargetLanguage(ids, target).stream()
                .collect(Collectors.toMap(MessageTranslationEntity::getMessageId, Function.identity(), (a, b) -> a));

        List<MessageTranslation> out = new ArrayList<>();
        UtilityChatModelService.ResolvedChatModel model = null;
        for (UUID id : ids) {
            ConversationMessageEntity message = messages.get(id);
            String content = message.getContent() == null ? "" : message.getContent();
            String hash = sha256(content);
            MessageTranslationEntity hit = cache.get(id);
            if (hit != null && hash.equals(hit.getContentSha256())) {
                out.add(new MessageTranslation(id, hit.getTranslatedText(), hit.getSourceLanguage(), hit.isUnchanged(), true));
                continue;
            }
            if (content.isBlank()) {
                out.add(new MessageTranslation(id, content, null, true, false));
                continue;
            }
            if (model == null) {
                model = utilityChatModels.utilityChatModel(conversation.getEnvironmentId())
                        .orElseThrow(() -> new ConflictException("NO_CHAT_MODEL",
                                "Translation needs a chat model in this project — add one under Models.", List.of()));
            }
            Translated translated = callModel(model, content, target);
            boolean unchanged = isUnchanged(content, translated, target);
            String text = unchanged ? content : translated.text();
            save(hit, id, target, hash, text, translated.sourceLanguage(), unchanged, model.modelConfigId());
            out.add(new MessageTranslation(id, text, translated.sourceLanguage(), unchanged, false));
        }
        return new TranslateResponse(target, out);
    }

    Translated callModel(UtilityChatModelService.ResolvedChatModel model, String content, String target) {
        String language = languageName(target);
        String text = content.length() > MAX_CHARS ? content.substring(0, MAX_CHARS) : content;
        Future<ChatResponse> call = modelExecutor.submit(() ->
                model.model().chat(SystemMessage.from(SYSTEM_PROMPT.formatted(language, language)), UserMessage.from(text)));
        ChatResponse response;
        try {
            response = call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            log.warn("Translation with model '{}' timed out after {}", model.modelName(), timeout);
            throw new RuntimeApiException(502, "TRANSLATION_FAILED",
                    "The translation model did not answer within " + timeout.toSeconds() + "s — try again later");
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw unreachable(model, e);
        } catch (ExecutionException e) {
            throw unreachable(model, e.getCause() == null ? e : e.getCause());
        }
        String answer = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
        return parse(answer).orElseThrow(() -> new RuntimeApiException(502, "TRANSLATION_FAILED", "The translation model returned an empty answer"));
    }

    private static RuntimeApiException unreachable(UtilityChatModelService.ResolvedChatModel model, Throwable cause) {
        log.warn("Translation with model '{}' failed: {}", model.modelName(), cause.toString());
        return new RuntimeApiException(502, "TRANSLATION_FAILED", "The translation model could not be reached — try again later");
    }

    /** {@code {"sourceLanguage", "translation"}} (possibly fenced), else the whole answer as the translation. */
    static Optional<Translated> parse(String answer) {
        if (answer == null || answer.isBlank()) {
            return Optional.empty();
        }
        Matcher m = JSON_OBJECT.matcher(answer);
        if (m.find()) {
            try {
                JsonNode node = MAPPER.readTree(m.group());
                JsonNode translation = node.get("translation");
                if (translation != null && translation.isTextual()) {
                    JsonNode source = node.get("sourceLanguage");
                    String lang = source != null && source.isTextual() && !source.asText().isBlank()
                            && source.asText().trim().length() <= 16 ? source.asText().trim() : null;
                    return Optional.of(new Translated(translation.asText(), lang));
                }
            } catch (Exception ignored) {
                // not JSON after all: the answer is the translation
            }
        }
        return Optional.of(new Translated(answer.strip(), null));
    }

    static boolean isUnchanged(String original, Translated translated, String target) {
        if (translated.sourceLanguage() != null && primary(translated.sourceLanguage()).equals(primary(target))) {
            return true;
        }
        return translated.text().strip().equals(original.strip());
    }

    static String normalizeLanguage(String raw) {
        String value = raw == null || raw.isBlank() ? "en" : raw.trim();
        if (!LANGUAGE_TAG.matcher(value).matches()) {
            throw new IllegalArgumentException("targetLanguage must be a language code such as \"en\" or \"pt-BR\"");
        }
        return Locale.forLanguageTag(value).toLanguageTag();
    }

    static String languageName(String tag) {
        String name = Locale.forLanguageTag(tag).getDisplayName(Locale.ENGLISH);
        return name == null || name.isBlank() ? tag : name;
    }

    private static String primary(String tag) {
        return tag.toLowerCase(Locale.ROOT).split("[-_]")[0];
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void save(MessageTranslationEntity existing, UUID messageId, String target, String hash, String text,
                      String sourceLanguage, boolean unchanged, UUID modelConfigId) {
        MessageTranslationEntity row = existing != null ? existing : MessageTranslationEntity.builder()
                .messageId(messageId).targetLanguage(target).build();
        row.setContentSha256(hash);
        row.setTranslatedText(text);
        row.setSourceLanguage(sourceLanguage);
        row.setUnchanged(unchanged);
        row.setModelConfigId(modelConfigId);
        row.setCreatedAt(Instant.now());
        try {
            translationRepository.save(row);
        } catch (DataIntegrityViolationException e) {
            // A concurrent request cached the same message first — its row is as good as ours.
            log.debug("Translation of {} into {} was cached concurrently", messageId, target);
        }
    }
}
