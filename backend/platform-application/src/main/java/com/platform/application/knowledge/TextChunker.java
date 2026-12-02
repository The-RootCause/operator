package com.platform.application.knowledge;

import java.util.ArrayList;
import java.util.List;

/**
 * Deliberately simple fixed-size character chunker for {@link KnowledgeIngestionService} — this
 * platform doesn't need semantic/sentence-aware chunking to prove the real fetch &rarr; embed
 * &rarr; store pipeline works end to end. Breaks on the nearest preceding whitespace within the
 * last 20% of a chunk when one exists, so words aren't usually split mid-token; falls back to a
 * hard cut otherwise.
 */
final class TextChunker {

    private TextChunker() {
    }

    static List<String> chunk(String text, int chunkSize) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return chunks;
        }
        String trimmed = text.strip();
        int size = Math.max(chunkSize, 100);
        int start = 0;
        while (start < trimmed.length()) {
            int end = Math.min(start + size, trimmed.length());
            if (end < trimmed.length()) {
                int softBreak = trimmed.lastIndexOf(' ', end);
                int minBreak = start + (int) (size * 0.8);
                if (softBreak > minBreak) {
                    end = softBreak;
                }
            }
            String piece = trimmed.substring(start, end).strip();
            if (!piece.isEmpty()) {
                chunks.add(piece);
            }
            start = end;
        }
        return chunks;
    }
}
