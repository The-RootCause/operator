package com.platform.langchain4j.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Ollama root URL people paste must reach the OpenAI-compatible /v1 API (without this, a 404). */
class OllamaUrlsTest {

    @Test
    void rootUrlGetsV1() {
        assertEquals("http://host.docker.internal:11434/v1", OllamaUrls.openAiBase("http://host.docker.internal:11434"));
        assertEquals("http://host.docker.internal:11434/v1", OllamaUrls.openAiBase("http://host.docker.internal:11434/"));
    }

    @Test
    void v1UrlIsKept() {
        assertEquals("http://localhost:11434/v1", OllamaUrls.openAiBase("http://localhost:11434/v1/"));
        assertEquals("https://proxy.example.com/ollama/V1", OllamaUrls.openAiBase(" https://proxy.example.com/ollama/V1 "));
    }

    @Test
    void nativeApiPathIsMappedToV1() {
        assertEquals("http://localhost:11434/v1", OllamaUrls.openAiBase("http://localhost:11434/api"));
    }

    @Test
    void blankFallsBackToTheLocalDefault() {
        assertEquals(OllamaUrls.DEFAULT_BASE, OllamaUrls.openAiBase(null));
        assertEquals(OllamaUrls.DEFAULT_BASE, OllamaUrls.openAiBase("  "));
    }
}
