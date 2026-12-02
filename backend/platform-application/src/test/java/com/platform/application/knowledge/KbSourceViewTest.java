package com.platform.application.knowledge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KbSourceViewTest {

    @Test
    void uploadDropsTheStoredUuidPrefix() {
        assertEquals("guide.md", KbSourceView.displayNameOf("UPLOADED_OBJECT",
                "/data/kb-uploads/kb/7c9e6679-7425-40de-944b-e07fc1f90ae7-guide.md"));
    }

    @Test
    void uploadWithoutAPrefixKeepsItsName() {
        assertEquals("guide.md", KbSourceView.displayNameOf("UPLOADED_OBJECT", "/data/kb-uploads/kb/guide.md"));
        // A name that is only a UUID plus dash keeps everything (never an empty name).
        assertEquals("7c9e6679-7425-40de-944b-e07fc1f90ae7-",
                KbSourceView.displayNameOf("UPLOADED_OBJECT", "/x/7c9e6679-7425-40de-944b-e07fc1f90ae7-"));
    }

    @Test
    void gitFileIsItsBaseNameAndUrlIsUnchanged() {
        assertEquals("faq.md", KbSourceView.displayNameOf("GIT_FILE", "docs/faq.md"));
        assertEquals("https://example.com/a/b", KbSourceView.displayNameOf("URL", "https://example.com/a/b"));
    }
}
