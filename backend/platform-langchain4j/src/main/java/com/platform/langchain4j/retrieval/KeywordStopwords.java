package com.platform.langchain4j.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A small multilingual stopword list for keyword search under Postgres' {@code simple} text-search
 * configuration, which keeps every word. Without it, a question's "is", "the" or "of" match nearly
 * every chunk, and a chunk sharing only those words can outrank a real match. A language
 * configuration ({@code english}, {@code german}, …) drops its own stopwords and doesn't use this.
 *
 * <p>Covers the most common function words of English, French, German, Spanish, Italian, Portuguese
 * and Dutch, plus single letters (the {@code s} of "what's").
 */
public final class KeywordStopwords {

    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

    static final Set<String> WORDS = Set.copyOf(List.of( // languages share words: copyOf dedupes
            // English
            "a", "about", "above", "after", "again", "all", "am", "an", "and", "any", "are", "as", "at", "be",
            "because", "been", "before", "being", "between", "both", "but", "by", "can", "could", "did", "do",
            "does", "doing", "down", "during", "each", "few", "for", "from", "further", "had", "has", "have",
            "having", "he", "her", "here", "hers", "him", "his", "how", "i", "if", "in", "into", "is", "it",
            "its", "just", "me", "more", "most", "my", "no", "nor", "not", "now", "of", "off", "on", "once",
            "only", "or", "other", "our", "ours", "out", "over", "own", "same", "she", "should", "so", "some",
            "such", "than", "that", "the", "their", "theirs", "them", "then", "there", "these", "they", "this",
            "those", "through", "to", "too", "under", "until", "up", "very", "was", "we", "were", "what", "when",
            "where", "which", "while", "who", "whom", "why", "will", "with", "would", "you", "your", "yours",
            // French
            "au", "aux", "avec", "ce", "ces", "cette", "dans", "de", "des", "du", "elle", "en", "est", "et",
            "il", "ils", "je", "la", "le", "les", "leur", "lui", "ma", "mais", "mes", "mon", "ne", "nous",
            "ou", "par", "pas", "pour", "qu", "que", "qui", "sa", "se", "ses", "son", "sont", "sur", "ta",
            "te", "tes", "ton", "tu", "un", "une", "vos", "votre", "vous",
            // German
            "aber", "als", "auch", "auf", "aus", "bei", "bin", "bis", "das", "dass", "dem", "den", "der", "des",
            "die", "doch", "ein", "eine", "einem", "einen", "einer", "eines", "er", "es", "für", "hat", "ich",
            "ihr", "im", "ist", "mit", "nach", "nicht", "noch", "nur", "oder", "sich", "sie", "sind", "über",
            "um", "und", "uns", "vom", "von", "vor", "war", "was", "wie", "wir", "wird", "zu", "zum", "zur",
            // Spanish
            "al", "como", "con", "del", "el", "ella", "ellos", "es", "esta", "este", "esto", "hay", "las", "lo",
            "los", "más", "mi", "muy", "para", "pero", "por", "qué", "se", "si", "sin", "su", "sus", "tu", "y", "ya",
            // Italian
            "che", "chi", "con", "da", "dei", "della", "di", "gli", "ha", "il", "io", "lei", "lui", "nel",
            "nella", "non", "per", "sono", "uno",
            // Portuguese
            "ao", "as", "com", "da", "das", "do", "dos", "é", "em", "na", "nas", "no", "nos", "os", "uma", "um",
            // Dutch
            "dat", "een", "het", "ik", "is", "met", "niet", "op", "te", "van", "voor", "wat", "zijn"));

    private KeywordStopwords() {
    }

    public static boolean isStopword(String word) {
        String w = word.toLowerCase(Locale.ROOT);
        return w.length() <= 1 || WORDS.contains(w);
    }

    /**
     * {@code query} without its stopwords: its remaining words joined by spaces, or an empty string
     * when every word is a stopword (then there is nothing to match on).
     */
    public static String withoutStopwords(String query) {
        if (query == null) {
            return "";
        }
        List<String> kept = new ArrayList<>();
        for (String word : NON_WORD.split(query)) {
            if (!word.isEmpty() && !isStopword(word)) {
                kept.add(word);
            }
        }
        return String.join(" ", kept);
    }
}
