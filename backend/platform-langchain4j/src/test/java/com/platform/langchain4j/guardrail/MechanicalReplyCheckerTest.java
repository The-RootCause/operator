package com.platform.langchain4j.guardrail;

import com.platform.langchain4j.guardrail.MechanicalReplyChecker.LanguageExpectation;
import com.platform.langchain4j.guardrail.MechanicalReplyChecker.Violation;
import com.platform.langchain4j.runtime.ReplyGuardrailOptions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MechanicalReplyCheckerTest {

    private static ReplyGuardrailOptions options(Integer maxSentences, boolean language, boolean narration,
                                                 List<String> forbidden, List<String> required,
                                                 List<ReplyGuardrailOptions.OrderingRule> ordering) {
        return new ReplyGuardrailOptions(maxSentences, language ? new ReplyGuardrailOptions.LanguageMatch(null) : null,
                narration, forbidden, required, ordering, null, null);
    }

    private static List<String> rules(List<Violation> violations) {
        return violations.stream().map(Violation::rule).toList();
    }

    @Test
    void maxSentences() {
        ReplyGuardrailOptions o = options(2, false, false, null, null, null);
        assertTrue(MechanicalReplyChecker.check("One. Two!", o, LanguageExpectation.NONE, List.of()).isEmpty());
        List<Violation> v = MechanicalReplyChecker.check("One. Two! Three?", o, LanguageExpectation.NONE, List.of());
        assertEquals(List.of("maxSentences"), rules(v));
        assertTrue(v.get(0).message().contains("3 sentences"));
    }

    @Test
    void sentenceCountingIgnoresAbbreviationsDecimalsAndCountsLines() {
        assertEquals(1, MechanicalReplyChecker.countSentences("The fee is 3.50 EUR, e.g. for express delivery."));
        assertEquals(2, MechanicalReplyChecker.countSentences("Hello Dr. Smith. How are you"));
        assertEquals(3, MechanicalReplyChecker.countSentences("Options:\n- first\n- second"));
        assertEquals(0, MechanicalReplyChecker.countSentences("  "));
        assertEquals(1, MechanicalReplyChecker.countSentences("Done... "));
    }

    @Test
    void languageMatchComparesWithTheExpectation() {
        ReplyGuardrailOptions o = options(null, true, false, null, null, null);
        LanguageExpectation german = new LanguageExpectation("de", "customer");
        List<Violation> v = MechanicalReplyChecker.check("I can help you with your order today, please wait a moment.",
                o, german, List.of());
        assertEquals(List.of("languageMatch"), rules(v));
        assertTrue(v.get(0).message().contains("German"));
        assertTrue(MechanicalReplyChecker.check("Ich kann Ihnen gerne mit Ihrer Bestellung helfen.", o, german, List.of()).isEmpty());
        // short reply: no decision, no violation
        assertTrue(MechanicalReplyChecker.check("OK, thanks!", o, german, List.of()).isEmpty());
        // no expectation: quiet
        assertTrue(MechanicalReplyChecker.check("I can help you with your order today.", o, LanguageExpectation.NONE,
                List.of()).isEmpty());
    }

    @Test
    void toolNarration() {
        ReplyGuardrailOptions o = options(null, false, true, null, null, null);
        List<String> tools = List.of("lookup_order", "search");
        assertEquals(List.of("toolNarration"), rules(MechanicalReplyChecker.check(
                "I will now call the order lookup tool for you.", o, LanguageExpectation.NONE, tools)));
        assertEquals(List.of("toolNarration"), rules(MechanicalReplyChecker.check(
                "Let me use the search function.", o, LanguageExpectation.NONE, tools)));
        assertEquals(List.of("toolNarration"), rules(MechanicalReplyChecker.check(
                "Calling the `lookup_order` tool now.", o, LanguageExpectation.NONE, tools)));
        assertEquals(List.of("toolNarration"), rules(MechanicalReplyChecker.check(
                "I checked lookup_order and it says shipped.", o, LanguageExpectation.NONE, tools)));
        assertEquals(List.of("toolNarration"), rules(MechanicalReplyChecker.check(
                "{\"name\": \"lookup_order\", \"arguments\": {}}", o, LanguageExpectation.NONE, List.of())));
        // plain words that happen to be tool names, and ordinary prose, are fine
        assertTrue(MechanicalReplyChecker.check("Your order has shipped; you can search for it on the tracking page.",
                o, LanguageExpectation.NONE, tools).isEmpty());
        assertNull(MechanicalReplyChecker.findNarration("I will send you an email shortly.", tools));
    }

    @Test
    void forbiddenAndRequiredPatternsAreCaseInsensitive() {
        ReplyGuardrailOptions o = options(null, false, false, List.of("as an ai"), List.of("thank(s| you)"), null);
        assertEquals(List.of("forbiddenPatterns", "requiredPatterns"),
                rules(MechanicalReplyChecker.check("As an AI I cannot do that.", o, LanguageExpectation.NONE, List.of())));
        assertTrue(MechanicalReplyChecker.check("THANK YOU for waiting.", o, LanguageExpectation.NONE, List.of()).isEmpty());
    }

    @Test
    void orderingRuleFlagsOnlyAWrongOrderWhenBothAppear() {
        ReplyGuardrailOptions o = options(null, false, false, null, null,
                List.of(new ReplyGuardrailOptions.OrderingRule("goodbye", "order number")));
        assertEquals(List.of("ordering"), rules(MechanicalReplyChecker.check(
                "Goodbye! Your order number is 42.", o, LanguageExpectation.NONE, List.of())));
        assertTrue(MechanicalReplyChecker.check("Your order number is 42. Goodbye!", o, LanguageExpectation.NONE,
                List.of()).isEmpty());
        assertTrue(MechanicalReplyChecker.check("Goodbye!", o, LanguageExpectation.NONE, List.of()).isEmpty());
    }

    @Test
    void customerLanguageBeatsTheDeclaredStateDefault() {
        LanguageExpectation e = MechanicalReplyChecker.expectLanguage("Bonjour, je voudrais annuler ma commande s'il vous plaît", "de");
        assertEquals("fr", e.language());
        assertEquals("customer", e.source());
        // too short to tell: the declared default decides
        LanguageExpectation fallback = MechanicalReplyChecker.expectLanguage("ok", "German");
        assertEquals("de", fallback.language());
        assertEquals("state", fallback.source());
        // short and nothing declared: quiet
        assertNotNull(MechanicalReplyChecker.expectLanguage("ok", null));
        assertNull(MechanicalReplyChecker.expectLanguage("ok", null).language());
    }
}
