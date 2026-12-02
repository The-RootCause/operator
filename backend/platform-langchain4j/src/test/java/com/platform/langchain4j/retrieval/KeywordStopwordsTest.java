package com.platform.langchain4j.retrieval;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KeywordStopwordsTest {

    @Test
    void dropsCommonWordsInSeveralLanguages() {
        assertEquals("policy office holidays", KeywordStopwords.withoutStopwords("What's the policy of the office on holidays?"));
        assertEquals("horaires bureau", KeywordStopwords.withoutStopwords("Ce sont les horaires du bureau ?"));
        assertEquals("Öffnungszeiten Büros", KeywordStopwords.withoutStopwords("Was sind die Öffnungszeiten des Büros?"));
    }

    @Test
    void keepsCodesAndNumbersAndIsEmptyForStopwordOnlyText() {
        assertEquals("error ZX 4471", KeywordStopwords.withoutStopwords("the error ZX-4471"));
        assertEquals("", KeywordStopwords.withoutStopwords("what is it of the"));
        assertEquals("", KeywordStopwords.withoutStopwords(null));
    }
}
