package com.platform.langchain4j.guardrail;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanguageHeuristicTest {

    @Test
    void detectsCommonLanguages() {
        assertEquals("en", LanguageHeuristic.detect("Could you please check the status of my order?").language());
        assertEquals("de", LanguageHeuristic.detect("Können Sie bitte den Status meiner Bestellung prüfen?").language());
        assertEquals("fr", LanguageHeuristic.detect("Pouvez-vous vérifier le statut de ma commande, merci").language());
        assertEquals("es", LanguageHeuristic.detect("¿Puede revisar el estado de mi pedido, por favor? Gracias").language());
        assertEquals("it", LanguageHeuristic.detect("Potete controllare lo stato del mio ordine? Grazie mille").language());
        assertEquals("nl", LanguageHeuristic.detect("Kunt u de status van mijn bestelling controleren? Bedankt").language());
        assertEquals("pt", LanguageHeuristic.detect("Você pode verificar o estado do meu pedido? Obrigado").language());
    }

    @Test
    void longWordsAreKeptAndDecideShortSentences() {
        // Four words, three of them long: only the long words can decide this.
        assertEquals("de", LanguageHeuristic.detect("Bestellung stornieren bitte danke").language());
        assertTrue(LanguageHeuristic.words("Bestellung stornieren").contains("bestellung"));
        assertTrue(LanguageHeuristic.words("Bestellung stornieren").contains("stornieren"));
    }

    @Test
    void ignoresEmailsAndUrls() {
        assertEquals(java.util.List.of("bitte", "an", "schreiben"),
                LanguageHeuristic.words("Bitte an the.support.team@example.com schreiben"));
        assertEquals(java.util.List.of("siehe"), LanguageHeuristic.words("Siehe https://www.example.com/the/help/page"));
        // A German reply full of English links/addresses stays German.
        assertEquals("de", LanguageHeuristic.detect("Sie können uns gerne unter help.desk@example.com erreichen oder "
                + "https://example.com/how-to-return-your-order lesen, danke").language());
    }

    @Test
    void shortTextStaysQuiet() {
        LanguageHeuristic.Detection d = LanguageHeuristic.detect("Danke!");
        assertFalse(d.decided());
        assertEquals(1, d.words());
        assertNull(LanguageHeuristic.detect("ok thanks").language());
        assertNull(LanguageHeuristic.detect("").language());
        assertNull(LanguageHeuristic.detect(null).language());
        assertNull(LanguageHeuristic.detect("info@example.com https://example.com").language());
    }

    @Test
    void mixedTextWithoutAClearWinnerStaysQuiet() {
        // Equal signals for two languages: no decision rather than a coin flip.
        assertNull(LanguageHeuristic.detect("merci danke gracias grazie").language());
        // A greeting in one language does not outweigh a sentence in another.
        assertEquals("en", LanguageHeuristic.detect("Hallo, I need help with my order please").language());
    }

    @Test
    void namesAndNormalisation() {
        assertEquals("German", LanguageHeuristic.displayName("de"));
        assertEquals("French", LanguageHeuristic.displayName("fr-CH"));
        assertEquals("xx", LanguageHeuristic.displayName("xx"));
        assertEquals("de", LanguageHeuristic.normalize("de-CH"));
        assertEquals("de", LanguageHeuristic.normalize("German"));
        assertEquals("es", LanguageHeuristic.normalize(" ES "));
        assertNull(LanguageHeuristic.normalize(" "));
    }
}
