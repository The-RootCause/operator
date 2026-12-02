package com.platform.application.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class VisionSupportTest {

    @Test
    void knownVisionFamilies_andExplicitOverride() throws Exception {
        assertThat(VisionSupport.supportsImages("gpt-4o-mini", null)).isTrue();
        assertThat(VisionSupport.supportsImages("claude-3-5-sonnet-latest", null)).isTrue();
        assertThat(VisionSupport.supportsImages("llava:13b", null)).isTrue();
        assertThat(VisionSupport.supportsImages("qwen2.5vl:7b", null)).isTrue();
        assertThat(VisionSupport.supportsImages("qwen2.5:3b", null)).isFalse();
        assertThat(VisionSupport.supportsImages("gpt-3.5-turbo", null)).isFalse();
        assertThat(VisionSupport.supportsImages(null, null)).isFalse();
        ObjectMapper json = new ObjectMapper();
        assertThat(VisionSupport.supportsImages("qwen2.5:3b", json.readTree("{\"vision\":true}"))).isTrue();
        assertThat(VisionSupport.supportsImages("gpt-4o", json.readTree("{\"vision\":false}"))).isFalse();
    }
}
