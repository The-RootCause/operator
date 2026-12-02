package com.platform.api.controller;

import com.platform.application.chat.ConversationTranslationService;
import com.platform.application.chat.ConversationTranslationService.TranslateRequest;
import com.platform.application.chat.ConversationTranslationService.TranslateResponse;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * {@code POST /api/v1/conversations/{id}/translate} — body {@code {"messageIds": [...], "targetLanguage": "en"}}
 * (≤ 20 ids of this conversation; language defaults to {@code en}) → {@code {targetLanguage,
 * translations: [{messageId, text, sourceLanguage, unchanged, cached}]}}. Uses the project's cheapest
 * chat model, cached per message + language (docs/transcript-translation.md). Membership via
 * {@code OrgAccessInterceptor}'s {@code {id}}-under-{@code /conversations/} rule. 400 for a bad
 * id/language, 409 {@code NO_CHAT_MODEL} when the project has no usable chat model, 502
 * {@code TRANSLATION_FAILED} when the model call fails.
 */
@RestController
public class ConversationTranslationController {

    private final ConversationTranslationService translationService;

    public ConversationTranslationController(ConversationTranslationService translationService) {
        this.translationService = translationService;
    }

    @PostMapping("/api/v1/conversations/{id}/translate")
    public TranslateResponse translate(@PathVariable UUID id, @RequestBody(required = false) TranslateRequest request) {
        return translationService.translate(id, request);
    }
}
