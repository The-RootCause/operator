package com.platform.langchain4j.guardrail;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Non-Latin scripts and the additional Latin languages. */
class LanguageHeuristicScriptsTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "sv | Hej, jag har en fråga om min beställning och leveransen",
            "da | Hej, jeg har et spørgsmål om min bestilling, hvad sker der? Tak",
            "no | Hei, jeg har et spørsmål om bestillingen min, hva skjer? Takk",
            "fi | Hei, minulla on kysymys tilaukseni toimitus on myöhässä, kiitos",
            "pl | Dzień dobry, mam pytanie dotyczące zamówienia, proszę o pomoc",
            "cs | Dobrý den, mám otázku k objednávce, prosím o pomoc",
            "tr | Merhaba, siparişim hakkında bir soru var, lütfen yardım edin",
            "ro | Bună ziua, am o întrebare despre comanda mea, vă rog să mă ajutați",
            "hu | Szia, kérdésem van a rendelésem kapcsán, köszönöm a segítséget",
    })
    void detectsAdditionalLatinLanguages(String expected, String text) {
        assertEquals(expected, LanguageHeuristic.detect(text).language(), text);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "el | Γεια σας, έχω μια ερώτηση για την παραγγελία μου",
            "he | שלום, יש לי שאלה לגבי ההזמנה שלי בבקשה",
            "ar | مرحبا، لدي سؤال حول طلبي من فضلك ساعدني",
            "fa | سلام، من یک سوال درباره سفارش خودم دارم لطفا کمک کنید چون",
            "zh | 你好，我想查询一下我的订单状态，谢谢",
            "ja | こんにちは、注文の状況を確認したいです。よろしくお願いします",
            "ko | 안녕하세요, 제 주문 상태를 확인하고 싶습니다 감사합니다",
            "hi | नमस्ते, मेरे ऑर्डर के बारे में एक सवाल है कृपया मदद करें",
            "th | สวัสดีครับ ผมอยากตรวจสอบสถานะคำสั่งซื้อของผม",
            "ru | Здравствуйте, у меня вопрос о моём заказе, где он сейчас? Ответьте, пожалуйста",
            "uk | Привіт, у мене є питання щодо мого замовлення, де воно зараз?",
    })
    void detectsScripts(String expected, String text) {
        assertEquals(expected, LanguageHeuristic.detect(text).language(), text);
    }

    @Test
    void cyrillicWithoutDistinguishingLettersIsTheFamily() {
        // Common to Russian and Ukrainian spelling: no ы/э/ъ/ё and no і/ї/є/ґ.
        String text = "Добро пожаловать, как дела, когда будет заказ";
        assertEquals(LanguageHeuristic.CYRILLIC, LanguageHeuristic.detect(text).language());
        assertTrue(LanguageHeuristic.sameLanguage(LanguageHeuristic.CYRILLIC, "ru"));
        assertTrue(LanguageHeuristic.sameLanguage("uk", LanguageHeuristic.CYRILLIC));
        assertFalse(LanguageHeuristic.sameLanguage("ru", "uk"));
        assertFalse(LanguageHeuristic.sameLanguage(LanguageHeuristic.CYRILLIC, "de"));
    }

    @Test
    void shortOrMixedScriptTextStaysQuiet() {
        assertNull(LanguageHeuristic.detect("谢谢").language(), "two characters");
        assertNull(LanguageHeuristic.detect("สวัสดี").language(), "one Thai word");
        assertNull(LanguageHeuristic.detect("Привет").language(), "one Cyrillic word");
        assertNull(LanguageHeuristic.detect("我的订单状态在哪里 my order").language(), "mixed scripts");
        // A Latin sentence with one foreign word stays decidable.
        assertEquals("en", LanguageHeuristic.detect("Could you please check the status of my order 注文").language());
    }

    @Test
    void danishAndNorwegianWithoutTellingWordsAreNotGuessed() {
        // Shared vocabulary only: no decision rather than a coin flip.
        assertNull(LanguageHeuristic.detect("jeg har det ikke").language());
    }

    @Test
    void namesAndAliases() {
        assertEquals("no", LanguageHeuristic.normalize("nb-NO"));
        assertEquals("Norwegian", LanguageHeuristic.displayName("nb"));
        assertEquals("ja", LanguageHeuristic.normalize("Japanese"));
        assertEquals("Korean", LanguageHeuristic.displayName("ko-KR"));
        assertEquals(LanguageHeuristic.CYRILLIC, LanguageHeuristic.normalize("cyrillic"));
    }

    @Test
    void languageMatchAcceptsTheCyrillicFamily() {
        var options = new com.platform.langchain4j.runtime.ReplyGuardrailOptions(null,
                new com.platform.langchain4j.runtime.ReplyGuardrailOptions.LanguageMatch(null), false, null, null, null,
                null, null);
        var family = new MechanicalReplyChecker.LanguageExpectation(LanguageHeuristic.CYRILLIC, "customer");
        assertTrue(MechanicalReplyChecker.check("Здравствуйте, ваш заказ уже в пути и скоро будет у вас", options,
                family, java.util.List.of()).isEmpty());
        assertEquals(1, MechanicalReplyChecker.check("Your order is on its way and will arrive soon", options,
                family, java.util.List.of()).size());
    }
}
