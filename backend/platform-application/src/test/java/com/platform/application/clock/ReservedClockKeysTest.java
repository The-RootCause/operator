package com.platform.application.clock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.validation.InvalidFieldException;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReservedClockKeysTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    @Test
    void reservedKeysAreStrippedAndParsed() throws Exception {
        JsonNode variables = json("{\"name\":\"Ada\",\"__clock_override\":\"2030-01-02T04:04:05+01:00\",\"__clock_frozen\":true}");
        ReservedClockKeys.Extracted extracted = ReservedClockKeys.extract(variables, "state.variables");

        assertThat(extracted.present()).isTrue();
        assertThat(extracted.variables()).isEqualTo(json("{\"name\":\"Ada\"}"));
        assertThat(extracted.pin()).isEqualTo(new ClockPin(Instant.parse("2030-01-02T03:04:05Z"), true));
        assertThat(extracted.presentField()).isEqualTo("state.variables.__clock_override");
        // The caller's node is not mutated.
        assertThat(variables.has("__clock_override")).isTrue();
    }

    @Test
    void noReservedKeys_passThroughUntouched() throws Exception {
        JsonNode variables = json("{\"name\":\"Ada\"}");
        ReservedClockKeys.Extracted extracted = ReservedClockKeys.extract(variables, "variables");
        assertThat(extracted.present()).isFalse();
        assertThat(extracted.pin()).isNull();
        assertThat(extracted.variables()).isSameAs(variables);
        assertThat(ReservedClockKeys.extract(null, "variables").present()).isFalse();
    }

    @Test
    void malformedValuesAre400WithTheReservedKeyAsField() throws Exception {
        assertThatThrownBy(() -> ReservedClockKeys.extract(json("{\"__clock_override\":\"soon\"}"), "variables"))
                .isInstanceOf(InvalidFieldException.class)
                .extracting("field").isEqualTo("variables.__clock_override");
        assertThatThrownBy(() -> ReservedClockKeys.extract(json("{\"__clock_override\":12}"), "variables"))
                .isInstanceOf(InvalidFieldException.class);
        assertThatThrownBy(() -> ReservedClockKeys.extract(json("{\"__clock_frozen\":\"true\"}"), "state.variables"))
                .isInstanceOf(InvalidFieldException.class)
                .extracting("field").isEqualTo("state.variables.__clock_frozen");
    }

    @Test
    void frozenFalseAlone_isPresentButNotAPin() throws Exception {
        ReservedClockKeys.Extracted extracted = ReservedClockKeys.extract(json("{\"__clock_frozen\":false}"), "variables");
        assertThat(extracted.present()).isTrue();
        assertThat(extracted.pin()).isNull();
        assertThat(extracted.variables()).isEqualTo(json("{}"));
    }

    @Test
    void nativeFieldsParse() throws Exception {
        assertThat(ClockPin.parse(null, null, "clockOverride", "clockFrozen")).isNull();
        assertThat(ClockPin.parse(json("\"2030-01-02T03:04:05Z\""), null, "clockOverride", "clockFrozen"))
                .isEqualTo(new ClockPin(Instant.parse("2030-01-02T03:04:05Z"), false));
        assertThat(ClockPin.parse(null, json("true"), "clockOverride", "clockFrozen"))
                .isEqualTo(new ClockPin(null, true));
        assertThatThrownBy(() -> ClockPin.parse(json("\"x\""), null, "clockOverride", "clockFrozen"))
                .extracting("field").isEqualTo("clockOverride");
    }
}
