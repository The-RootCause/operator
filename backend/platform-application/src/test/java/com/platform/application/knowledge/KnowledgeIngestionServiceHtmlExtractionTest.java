package com.platform.application.knowledge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression coverage for real HTML-&gt;readable-text extraction in
 * {@link KnowledgeIngestionService#fetchUrl} (package-private
 * {@link KnowledgeIngestionService#extractReadableText} is the pure, testable core of that fix):
 * before this, a URL source's raw HTML markup was chunked/embedded verbatim, tags and all.
 */
class KnowledgeIngestionServiceHtmlExtractionTest {

    @Test
    void extractsReadableTextFromHtmlDeclaredByContentType() {
        String html = "<html><head><title>Ignored</title><style>body{color:red}</style></head>"
                + "<body><h1>Welcome</h1><p>This is <b>real</b> content.</p>"
                + "<script>alert('should not appear')</script></body></html>";

        String text = KnowledgeIngestionService.extractReadableText(html, "https://example.com/page", "text/html; charset=utf-8");

        assertFalse(text.contains("<"), "extracted text must not contain raw HTML tags: " + text);
        assertFalse(text.contains("alert"), "script contents must not leak into extracted text: " + text);
        assertTrue(text.contains("Welcome"));
        assertTrue(text.contains("This is real content."));
    }

    @Test
    void sniffsHtmlByBodyWhenContentTypeHeaderIsAbsent() {
        String html = "<!DOCTYPE html><html><body><p>Sniffed as HTML</p></body></html>";

        String text = KnowledgeIngestionService.extractReadableText(html, "https://example.com/page", null);

        assertFalse(text.contains("<"));
        assertEquals("Sniffed as HTML", text);
    }

    @Test
    void leavesNonHtmlContentCompletelyUntouched() {
        String plainText = "Just plain text with a < sign and no html tags at all.";

        String text = KnowledgeIngestionService.extractReadableText(plainText, "https://example.com/readme.txt", "text/plain");

        assertEquals(plainText, text);
    }

    @Test
    void leavesJsonContentUntouchedEvenThoughItStartsWithoutContentTypeHint() {
        String json = "{\"title\": \"Not HTML\", \"body\": \"<not-a-real-tag>\"}";

        String text = KnowledgeIngestionService.extractReadableText(json, "https://example.com/data.json", "application/json");

        assertEquals(json, text);
    }

    @Test
    void handlesNullAndBlankGracefully() {
        assertEquals(null, KnowledgeIngestionService.extractReadableText(null, "https://example.com", "text/html"));
        assertEquals("", KnowledgeIngestionService.extractReadableText("", "https://example.com", "text/html"));
    }
}
