package com.platform.application.modelconfig;

import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectGuardrailVerifierModelResolverTest {

    private final UtilityChatModelService utility = mock(UtilityChatModelService.class);
    private final ProjectGuardrailVerifierModelResolver resolver = new ProjectGuardrailVerifierModelResolver(utility);
    private final UUID env = UUID.randomUUID();

    @Test
    void aNamedModelOfTheProjectWins() {
        UUID id = UUID.randomUUID();
        ChatModel named = mock(ChatModel.class);
        when(utility.chatModel(id, env)).thenReturn(Optional.of(new UtilityChatModelService.ResolvedChatModel(id, "small", named)));
        assertSame(named, resolver.resolve(env, id).orElseThrow());
        verify(utility, never()).utilityChatModel(env);
    }

    @Test
    void anUnusableOrForeignModelFallsBackToTheProjectUtilityModel() {
        UUID foreign = UUID.randomUUID();
        ChatModel utilityModel = mock(ChatModel.class);
        when(utility.chatModel(foreign, env)).thenReturn(Optional.empty());
        when(utility.utilityChatModel(env)).thenReturn(Optional.of(
                new UtilityChatModelService.ResolvedChatModel(UUID.randomUUID(), "cheap", utilityModel)));
        assertSame(utilityModel, resolver.resolve(env, foreign).orElseThrow());
        assertSame(utilityModel, resolver.resolve(env, null).orElseThrow());
    }

    @Test
    void noEnvironmentOrNoModelIsEmpty() {
        assertTrue(resolver.resolve(null, null).isEmpty());
        when(utility.utilityChatModel(env)).thenReturn(Optional.empty());
        assertTrue(resolver.resolve(env, null).isEmpty());
    }
}
