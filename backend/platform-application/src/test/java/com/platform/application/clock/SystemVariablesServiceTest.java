package com.platform.application.clock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.config.SystemVariablesProperties;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SystemVariablesServiceTest {

    static final UUID CONV = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    static final UUID ENV = UUID.fromString("00000000-0000-0000-0000-0000000000e1");

    final ConversationRepository conversations = mock(ConversationRepository.class);
    final ConversationStateRepository state = mock(ConversationStateRepository.class);
    final ConversationMessageRepository messages = mock(ConversationMessageRepository.class);
    final ConversationClock clock = new ConversationClock();
    final ConversationClockTest.MovableClock wall = new ConversationClockTest.MovableClock();
    SystemVariablesService service;

    @BeforeEach
    void setUp() {
        clock.setWallClock(wall);
        service = new SystemVariablesService(clock, conversations, state, messages, new ObjectMapper(), new SystemVariablesProperties("UTC"));
        when(state.findById(any())).thenReturn(Optional.empty());
    }

    private void givenConversation(Instant override, boolean frozen) {
        ConversationEntity conversation = ConversationEntity.builder().id(CONV).environmentId(ENV)
                .createdAt(ConversationClockTest.CREATED).clockOverride(override).clockFrozen(frozen).build();
        when(conversations.findById(CONV)).thenReturn(Optional.of(conversation));
    }

    private void givenState(String key, String value) {
        when(state.findById(new ConversationStateId(CONV, key))).thenReturn(Optional.of(
                ConversationStateEntity.builder().id(new ConversationStateId(CONV, key)).value(TextNode.valueOf(value)).build()));
    }

    @Test
    void valuesAreComputedFreshOnEveryCall() {
        givenConversation(null, false);
        ObjectNode first = service.compute(CONV, ENV);
        wall.advance(Duration.ofSeconds(61));
        ObjectNode second = service.compute(CONV, ENV);

        assertThat(second.get("vf_epoch_ms").asLong() - first.get("vf_epoch_ms").asLong()).isEqualTo(61_000);
        assertThat(first.get("vf_time").asText()).isEqualTo("10:00");
        assertThat(second.get("vf_time").asText()).isEqualTo("10:01");
    }

    @Test
    void allNamesAndFormats_withStateTimezoneAndLocale() {
        givenConversation(Instant.parse("2030-01-02T03:04:05.678Z"), true);
        givenState("timezone", "America/New_York");
        givenState("locale", "en-US");
        when(messages.countUserTurns(CONV)).thenReturn(4L);

        ObjectNode values = service.compute(CONV, null);

        assertThat(values.get("vf_now").asText()).isEqualTo("2030-01-01T22:04:05-05:00");
        assertThat(values.get("vf_now_utc").asText()).isEqualTo("2030-01-02T03:04:05Z");
        assertThat(values.get("vf_date").asText()).isEqualTo("2030-01-01");
        assertThat(values.get("vf_time").asText()).isEqualTo("22:04");
        assertThat(values.get("vf_weekday").asText()).isEqualTo("Tuesday");
        assertThat(values.get("vf_timezone").asText()).isEqualTo("America/New_York");
        assertThat(values.get("vf_epoch_ms").asLong()).isEqualTo(Instant.parse("2030-01-02T03:04:05.678Z").toEpochMilli());
        assertThat(values.get("conversation_id").asText()).isEqualTo(CONV.toString());
        assertThat(values.get("environment_id").asText()).isEqualTo(ENV.toString());
        assertThat(values.get("turn").asLong()).isEqualTo(4);
        assertThat(values.get("locale").asText()).isEqualTo("en-US");
        assertThat(values.get("clock_pinned").asBoolean()).isTrue();
        assertThat(values.fieldNames()).toIterable().containsExactlyElementsOf(com.platform.domain.SystemVariables.NAMES);
    }

    @Test
    void invalidStateTimezoneFallsBackToTheDefault_andNoConversationUsesTheWallClock() {
        givenConversation(null, false);
        givenState("timezone", "Mars/Olympus");
        assertThat(service.compute(CONV, ENV).get("vf_timezone").asText()).isEqualTo("UTC");

        ObjectNode none = service.compute(null, ENV);
        assertThat(none.get("conversation_id").isNull()).isTrue();
        assertThat(none.get("turn").asInt()).isZero();
        assertThat(none.get("locale").isNull()).isTrue();
        assertThat(none.get("vf_epoch_ms").asLong()).isEqualTo(ConversationClockTest.CREATED.toEpochMilli());
    }

    @Test
    void viewHasValuesAndClock_unknownIs404() {
        givenConversation(Instant.parse("2030-01-02T03:04:05Z"), false);
        wall.advance(Duration.ofMinutes(10));
        SystemVariablesService.SystemVariablesView view = service.view(CONV);
        assertThat(view.values().get("vf_now_utc").asText()).isEqualTo("2030-01-02T03:14:05Z");
        assertThat(view.clock().get("mode").asText()).isEqualTo("advancing");
        assertThat(view.clock().get("override").asText()).isEqualTo("2030-01-02T03:04:05Z");
        assertThat(view.clock().get("now").asText()).isEqualTo("2030-01-02T03:14:05Z");
        assertThat(view.clock().get("timezone").asText()).isEqualTo("UTC");

        when(conversations.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.view(UUID.randomUUID())).isInstanceOf(NoSuchElementException.class);
    }
}
