package com.platform.langchain4j.guardrail;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small, dependency-free language guess for reply checks ({@code languageMatch}, docs/reply-guardrails.md).
 *
 * <p>Two stages:
 * <ol>
 *   <li><b>Script.</b> When a non-Latin script carries most of the letters, the script decides: Greek →
 *       {@code el}, Hebrew → {@code he}, Devanagari → {@code hi}, Thai → {@code th}, Hangul → {@code ko},
 *       Han with kana → {@code ja}, Han without kana → {@code zh}, Arabic script → {@code ar} (or
 *       {@code fa}/{@code ur} with their own letters), Cyrillic → {@code ru} or {@code uk} only with
 *       letters unique to one of them, else the family {@code cyrillic}. Text mixing scripts without a
 *       clear majority is no decision.</li>
 *   <li><b>Latin.</b> Stop words, a lexicon of common long words, language-typical suffixes and letters
 *       for English, German, French, Spanish, Italian, Dutch, Portuguese, Swedish, Danish, Norwegian,
 *       Finnish, Polish, Czech, Turkish, Romanian and Hungarian.</li>
 * </ol>
 *
 * <p>Rules that matter for the checks:
 * <ul>
 *   <li>E-mail addresses and URLs are removed before counting.</li>
 *   <li>Every word is kept, whatever its length; words of five or more letters are what makes a short
 *       message decidable.</li>
 *   <li>Short text stays quiet: fewer than {@link #MIN_WORDS} words (or {@link #MIN_SCRIPT_CHARS} letters
 *       for scripts written without spaces), or no clear winner, gives {@code null}. Callers never fall
 *       back to earlier turns.</li>
 * </ul>
 * Compare results with {@link #sameLanguage}, which understands the {@code cyrillic} family.
 */
public final class LanguageHeuristic {

    /** Fewer words than this never decides. */
    public static final int MIN_WORDS = 4;
    /** Fewer letters than this never decides a script written without spaces (Han, kana, Thai). */
    public static final int MIN_SCRIPT_CHARS = 6;
    /** The Cyrillic family code when Russian and Ukrainian can't be told apart. */
    public static final String CYRILLIC = "cyrillic";
    private static final int MIN_SCORE = 2;
    private static final double MIN_MARGIN = 1.5;
    private static final double SCRIPT_MAJORITY = 0.6;

    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+");
    private static final Pattern EMAIL = Pattern.compile("[\\p{L}\\p{N}._%+-]+@[\\p{L}\\p{N}.-]+\\.\\p{L}{2,}");
    private static final Pattern WORD = Pattern.compile("\\p{L}+");

    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("en", "English"), Map.entry("de", "German"), Map.entry("fr", "French"),
            Map.entry("es", "Spanish"), Map.entry("it", "Italian"), Map.entry("nl", "Dutch"),
            Map.entry("pt", "Portuguese"), Map.entry("sv", "Swedish"), Map.entry("da", "Danish"),
            Map.entry("no", "Norwegian"), Map.entry("fi", "Finnish"), Map.entry("pl", "Polish"),
            Map.entry("cs", "Czech"), Map.entry("tr", "Turkish"), Map.entry("ro", "Romanian"),
            Map.entry("hu", "Hungarian"), Map.entry("ru", "Russian"), Map.entry("uk", "Ukrainian"),
            Map.entry(CYRILLIC, "the customer's language (Cyrillic script)"), Map.entry("el", "Greek"),
            Map.entry("ar", "Arabic"), Map.entry("fa", "Persian"), Map.entry("ur", "Urdu"),
            Map.entry("he", "Hebrew"), Map.entry("zh", "Chinese"), Map.entry("ja", "Japanese"),
            Map.entry("ko", "Korean"), Map.entry("hi", "Hindi"), Map.entry("th", "Thai"));

    /** Codes of the Cyrillic family ({@link #CYRILLIC} matches any of them). */
    private static final Set<String> CYRILLIC_FAMILY = Set.of(CYRILLIC, "ru", "uk", "bg", "sr", "mk", "be");
    /** Aliases accepted by {@link #normalize}. */
    private static final Map<String, String> ALIASES = Map.of("nb", "no", "nn", "no", "iw", "he", "cz", "cs");

    private static final Map<String, Set<String>> STOP_WORDS = Map.ofEntries(
            Map.entry("en", Set.of("the", "and", "is", "are", "you", "your", "i", "my", "we", "it", "to", "of", "in",
                    "for", "with", "this", "that", "can", "will", "not", "have", "has", "be", "on", "me", "our", "do",
                    "how", "what", "please", "thank", "thanks", "hello", "need", "help", "would", "could", "there", "was")),
            Map.entry("de", Set.of("der", "die", "das", "und", "ist", "sind", "ich", "du", "sie", "wir", "nicht", "mit",
                    "ein", "eine", "einen", "mein", "meine", "ihr", "ihre", "für", "auf", "zu", "den", "dem", "des", "es",
                    "bitte", "danke", "hallo", "wie", "was", "kann", "können", "haben", "habe", "hat", "auch", "noch",
                    "aber", "wird", "uns", "mir", "mich", "dich", "gerne", "gern", "bei", "von")),
            Map.entry("fr", Set.of("le", "la", "les", "et", "est", "je", "vous", "nous", "il", "elle", "une", "un", "des",
                    "du", "pour", "avec", "pas", "ne", "mon", "ma", "mes", "votre", "vos", "sur", "au", "aux", "ce",
                    "cette", "merci", "bonjour", "oui", "suis", "avez", "pouvez", "peux", "dans", "qui", "que", "très", "aussi")),
            Map.entry("es", Set.of("el", "la", "los", "las", "y", "es", "yo", "usted", "nosotros", "una", "un", "del",
                    "para", "con", "por", "no", "mi", "mis", "su", "sus", "que", "en", "lo", "gracias", "hola", "sí",
                    "está", "estoy", "puede", "puedo", "tengo", "tiene", "pero", "muy", "también", "como", "cómo", "qué")),
            Map.entry("it", Set.of("il", "lo", "la", "gli", "le", "e", "è", "io", "lei", "noi", "una", "un", "del",
                    "della", "per", "con", "non", "mio", "mia", "suo", "sua", "che", "di", "da", "grazie", "ciao",
                    "buongiorno", "sono", "può", "posso", "ho", "ha", "anche", "ma", "molto", "come", "questo", "questa")),
            Map.entry("nl", Set.of("de", "het", "een", "en", "is", "zijn", "ik", "je", "jij", "u", "we", "wij", "niet",
                    "met", "voor", "op", "van", "mijn", "uw", "jouw", "dat", "dit", "er", "maar", "ook", "bedankt",
                    "hallo", "graag", "kan", "kunt", "heb", "hebt", "heeft", "wat", "hoe", "naar", "bij")),
            Map.entry("pt", Set.of("o", "os", "as", "e", "é", "eu", "você", "nós", "uma", "um", "do", "da", "dos", "das",
                    "para", "com", "não", "meu", "minha", "seu", "sua", "que", "em", "obrigado", "obrigada", "olá",
                    "sim", "estou", "pode", "posso", "tenho", "tem", "mas", "muito", "também", "como", "isso", "no", "na")),
            Map.entry("sv", Set.of("och", "är", "det", "att", "jag", "inte", "ett", "på", "med", "för", "som", "har",
                    "vi", "du", "kan", "min", "mitt", "mina", "hej", "tack", "vad", "hur", "eller", "men", "också",
                    "jättebra", "skulle", "ni", "er", "den", "om", "till", "från")),
            Map.entry("da", Set.of("og", "er", "det", "at", "jeg", "ikke", "et", "på", "med", "for", "som", "har",
                    "vi", "du", "kan", "min", "mit", "mine", "hej", "tak", "hvad", "hvordan", "eller", "men", "også",
                    "skal", "vil", "jer", "til", "fra", "mig", "nogen")),
            Map.entry("no", Set.of("og", "er", "det", "at", "jeg", "ikke", "et", "på", "med", "for", "som", "har",
                    "vi", "du", "kan", "min", "mitt", "mine", "hei", "takk", "hva", "hvordan", "eller", "men", "også",
                    "skal", "vil", "dere", "til", "fra", "meg", "noen", "ikkje")),
            Map.entry("fi", Set.of("ja", "on", "ei", "se", "että", "minä", "sinä", "hän", "me", "te", "he", "olen",
                    "ole", "kiitos", "hei", "mutta", "kun", "tämä", "mitä", "voi", "voitko", "minun", "sinun", "myös",
                    "onko", "kanssa", "tai", "vain")),
            Map.entry("pl", Set.of("na", "nie", "jest", "to", "się", "że", "do", "jak", "mój", "moja", "moje",
                    "dziękuję", "proszę", "czy", "ale", "tak", "jestem", "mam", "pan", "pani", "dla", "od", "po",
                    "co", "już", "przez", "jeszcze", "bardzo")),
            Map.entry("cs", Set.of("je", "se", "na", "ne", "to", "že", "jak", "můj", "moje", "děkuji", "prosím", "ale",
                    "jsem", "není", "mám", "pro", "od", "po", "co", "už", "jsou", "také", "velmi", "dobrý", "den", "vám")),
            Map.entry("tr", Set.of("ve", "bir", "bu", "ne", "için", "ile", "ben", "sen", "değil", "var", "yok",
                    "teşekkürler", "teşekkür", "lütfen", "merhaba", "nasıl", "mı", "mi", "çok", "ama", "benim",
                    "sizin", "evet", "hayır", "şu", "olarak", "daha")),
            Map.entry("ro", Set.of("și", "şi", "este", "nu", "în", "la", "cu", "pe", "eu", "tu", "mulțumesc",
                    "mulţumesc", "vă", "rog", "sunt", "pentru", "ce", "care", "am", "meu", "mea", "dar", "foarte",
                    "bună", "acest", "această", "aș", "puteți")),
            Map.entry("hu", Set.of("és", "az", "nem", "van", "egy", "hogy", "én", "te", "ez", "köszönöm", "kérem",
                    "szia", "igen", "meg", "vagy", "nekem", "már", "még", "mint", "csak", "nagyon", "vagyok", "lenne")));

    /** Common words of five or more letters: these are what decide a short sentence. */
    private static final Map<String, Set<String>> LONG_WORDS = Map.ofEntries(
            Map.entry("en", Set.of("please", "thanks", "hello", "order", "would", "could", "there", "about", "which",
                    "where", "should", "today", "account", "delivery", "refund", "question", "information")),
            Map.entry("de", Set.of("bitte", "danke", "hallo", "möchte", "möchten", "bestellung", "können", "würde",
                    "haben", "heute", "frage", "lieferung", "konto", "rechnung", "vielen", "leider", "schon", "nicht")),
            Map.entry("fr", Set.of("merci", "bonjour", "commande", "pouvez", "voudrais", "aujourd", "question",
                    "livraison", "compte", "facture", "beaucoup", "votre", "notre", "avoir", "faire")),
            Map.entry("es", Set.of("gracias", "pedido", "quiero", "quisiera", "puede", "tengo", "entrega", "cuenta",
                    "factura", "pregunta", "ayuda", "buenos", "también", "muchas")),
            Map.entry("it", Set.of("grazie", "ordine", "vorrei", "posso", "buongiorno", "consegna", "conto",
                    "fattura", "domanda", "aiuto", "anche", "molto", "questo", "questa")),
            Map.entry("nl", Set.of("bedankt", "bestelling", "graag", "alstublieft", "levering", "rekening", "factuur",
                    "vraag", "hulp", "wilt", "kunnen", "hebben", "vandaag")),
            Map.entry("pt", Set.of("obrigado", "obrigada", "pedido", "gostaria", "posso", "entrega", "conta",
                    "fatura", "pergunta", "ajuda", "também", "muito", "você")),
            Map.entry("sv", Set.of("beställning", "leverans", "faktura", "fråga", "hjälp", "skulle", "kunde",
                    "idag", "också", "mycket", "tacksam")),
            Map.entry("da", Set.of("bestilling", "levering", "faktura", "spørgsmål", "hjælp", "gerne", "kunne",
                    "dag", "også", "meget", "venlig")),
            Map.entry("no", Set.of("bestilling", "levering", "faktura", "spørsmål", "hjelp", "gjerne", "kunne",
                    "dag", "også", "veldig", "vennlig")),
            Map.entry("fi", Set.of("kiitos", "tilaus", "tilaukseni", "toimitus", "lasku", "kysymys", "apua",
                    "haluaisin", "voisitteko", "tänään", "paljon")),
            Map.entry("pl", Set.of("dziękuję", "proszę", "zamówienie", "dostawa", "faktura", "pytanie", "pomoc",
                    "chciałbym", "chciałabym", "dzisiaj", "bardzo")),
            Map.entry("cs", Set.of("děkuji", "prosím", "objednávka", "objednávku", "doručení", "faktura", "otázka",
                    "pomoc", "chtěl", "chtěla", "dnes", "velmi")),
            Map.entry("tr", Set.of("teşekkürler", "lütfen", "merhaba", "sipariş", "siparişim", "teslimat", "fatura",
                    "soru", "yardım", "istiyorum", "bugün")),
            Map.entry("ro", Set.of("mulțumesc", "comanda", "comandă", "livrare", "factura", "întrebare", "ajutor",
                    "doresc", "astăzi", "foarte")),
            Map.entry("hu", Set.of("köszönöm", "kérem", "rendelés", "rendelésem", "szállítás", "számla", "kérdés",
                    "segítség", "szeretném", "szeretnék", "ma", "nagyon")));

    private record Suffix(String language, String suffix) {
    }

    private static final List<Suffix> SUFFIXES = List.of(
            new Suffix("en", "ing"), new Suffix("en", "tion"), new Suffix("en", "ness"), new Suffix("en", "ly"),
            new Suffix("de", "ung"), new Suffix("de", "heit"), new Suffix("de", "keit"), new Suffix("de", "lich"),
            new Suffix("de", "ieren"), new Suffix("de", "schaft"),
            new Suffix("fr", "ement"), new Suffix("fr", "eux"), new Suffix("fr", "ais"), new Suffix("fr", "ez"),
            new Suffix("es", "ción"), new Suffix("es", "mente"), new Suffix("es", "amos"), new Suffix("es", "ado"),
            new Suffix("it", "zione"), new Suffix("it", "mente"), new Suffix("it", "iamo"), new Suffix("it", "ato"),
            new Suffix("nl", "heid"), new Suffix("nl", "lijk"), new Suffix("nl", "ing"),
            new Suffix("pt", "ção"), new Suffix("pt", "mente"), new Suffix("pt", "amos"), new Suffix("pt", "ado"),
            new Suffix("fi", "ssa"), new Suffix("fi", "ssä"), new Suffix("fi", "sta"), new Suffix("fi", "llä"),
            new Suffix("fi", "lla"), new Suffix("fi", "ksi"),
            new Suffix("pl", "ście"), new Suffix("pl", "ować"), new Suffix("pl", "anie"),
            new Suffix("cs", "ování"), new Suffix("cs", "ství"),
            new Suffix("tr", "ler"), new Suffix("tr", "lar"), new Suffix("tr", "yor"), new Suffix("tr", "miş"),
            new Suffix("ro", "ește"), new Suffix("ro", "ului"), new Suffix("ro", "ilor"),
            new Suffix("hu", "ság"), new Suffix("hu", "ség"), new Suffix("hu", "ban"), new Suffix("hu", "ben"));

    /** Letters that point to one Latin language (weight 1) or a few (weight 0.4 each). */
    private static final Map<Character, String[]> LETTERS = Map.ofEntries(
            Map.entry('ß', new String[]{"de"}), Map.entry('ü', new String[]{"de", "tr", "hu"}),
            Map.entry('ä', new String[]{"de", "sv", "fi"}), Map.entry('ö', new String[]{"de", "sv", "fi", "tr", "hu"}),
            Map.entry('å', new String[]{"sv", "da", "no"}), Map.entry('æ', new String[]{"da", "no"}),
            Map.entry('ø', new String[]{"da", "no"}), Map.entry('ñ', new String[]{"es"}),
            Map.entry('ç', new String[]{"fr", "pt", "tr"}), Map.entry('è', new String[]{"fr", "it"}),
            Map.entry('ê', new String[]{"fr", "pt"}), Map.entry('ã', new String[]{"pt"}), Map.entry('õ', new String[]{"pt"}),
            Map.entry('ł', new String[]{"pl"}), Map.entry('ą', new String[]{"pl"}), Map.entry('ę', new String[]{"pl"}),
            Map.entry('ś', new String[]{"pl"}), Map.entry('ż', new String[]{"pl"}), Map.entry('ź', new String[]{"pl"}),
            Map.entry('ń', new String[]{"pl"}), Map.entry('ř', new String[]{"cs"}), Map.entry('ů', new String[]{"cs"}),
            Map.entry('ě', new String[]{"cs"}), Map.entry('ı', new String[]{"tr"}), Map.entry('ğ', new String[]{"tr"}),
            Map.entry('ş', new String[]{"tr", "ro"}), Map.entry('ș', new String[]{"ro"}), Map.entry('ț', new String[]{"ro"}),
            Map.entry('ţ', new String[]{"ro"}), Map.entry('ă', new String[]{"ro"}), Map.entry('ő', new String[]{"hu"}),
            Map.entry('ű', new String[]{"hu"}));

    private LanguageHeuristic() {
    }

    /** The guess: {@code language} null = no decision; {@code words} = counted words after cleanup. */
    public record Detection(String language, int words) {
        public boolean decided() {
            return language != null;
        }
    }

    /** Language code of {@code text}, or a quiet (null) decision. */
    public static Detection detect(String text) {
        String cleaned = clean(text);
        List<String> words = words(cleaned);
        ScriptGuess script = scriptOf(cleaned);
        if (script != null) {
            return new Detection(script.language(), words.size());
        }
        if (scriptMixed(cleaned)) {
            return new Detection(null, words.size());
        }
        if (words.size() < MIN_WORDS) {
            return new Detection(null, words.size());
        }
        Map<String, Double> scores = new HashMap<>();
        for (String word : words) {
            STOP_WORDS.forEach((lang, set) -> {
                if (set.contains(word)) {
                    scores.merge(lang, 1.0, Double::sum);
                }
            });
            if (word.length() >= 5) {
                LONG_WORDS.forEach((lang, set) -> {
                    if (set.contains(word)) {
                        scores.merge(lang, 1.5, Double::sum);
                    }
                });
                for (Suffix suffix : SUFFIXES) {
                    if (word.endsWith(suffix.suffix())) {
                        scores.merge(suffix.language(), 0.5, Double::sum);
                    }
                }
            }
            scoreLetters(word, scores);
        }
        String best = null;
        double bestScore = 0;
        double second = 0;
        for (Map.Entry<String, Double> e : scores.entrySet()) {
            double score = e.getValue();
            if (score > bestScore) {
                second = bestScore;
                bestScore = score;
                best = e.getKey();
            } else if (score > second) {
                second = score;
            }
        }
        if (best == null || bestScore < MIN_SCORE || (second > 0 && bestScore < second * MIN_MARGIN)) {
            return new Detection(null, words.size());
        }
        return new Detection(best, words.size());
    }

    /**
     * Whether a detected language satisfies an expected one: equal codes, or the {@link #CYRILLIC} family
     * on either side matching any Cyrillic-script language.
     */
    public static boolean sameLanguage(String expected, String detected) {
        if (expected == null || detected == null) {
            return true;
        }
        if (expected.equals(detected)) {
            return true;
        }
        return (CYRILLIC.equals(expected) || CYRILLIC.equals(detected))
                && CYRILLIC_FAMILY.contains(expected) && CYRILLIC_FAMILY.contains(detected);
    }

    // ------------------------------------------------------------------ scripts

    private enum Script { LATIN, CYRILLIC, GREEK, ARABIC, HEBREW, HAN, KANA, HANGUL, DEVANAGARI, THAI, OTHER }

    private record ScriptGuess(String language) {
    }

    private static Script scriptOf(int codePoint) {
        Character.UnicodeScript s = Character.UnicodeScript.of(codePoint);
        return switch (s) {
            case LATIN -> Script.LATIN;
            case CYRILLIC -> Script.CYRILLIC;
            case GREEK -> Script.GREEK;
            case ARABIC -> Script.ARABIC;
            case HEBREW -> Script.HEBREW;
            case HAN -> Script.HAN;
            case HIRAGANA, KATAKANA -> Script.KANA;
            case HANGUL -> Script.HANGUL;
            case DEVANAGARI -> Script.DEVANAGARI;
            case THAI -> Script.THAI;
            default -> Script.OTHER;
        };
    }

    private static Map<Script, Integer> letterCounts(String text) {
        Map<Script, Integer> counts = new EnumMap<>(Script.class);
        text.codePoints().filter(Character::isLetter).forEach(cp -> counts.merge(scriptOf(cp), 1, Integer::sum));
        return counts;
    }

    /** A decision from a dominant non-Latin script, or null (Latin text, mixed, or too short). */
    private static ScriptGuess scriptOf(String text) {
        Map<Script, Integer> counts = letterCounts(text);
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        if (total == 0) {
            return null;
        }
        int han = counts.getOrDefault(Script.HAN, 0);
        int kana = counts.getOrDefault(Script.KANA, 0);
        int cjk = han + kana;
        // Han and kana count together for Japanese.
        if (cjk >= SCRIPT_MAJORITY * total) {
            if (cjk < MIN_SCRIPT_CHARS) {
                return new ScriptGuess(null);
            }
            return new ScriptGuess(kana > 0 ? "ja" : "zh");
        }
        for (Map.Entry<Script, Integer> e : counts.entrySet()) {
            Script script = e.getKey();
            if (script == Script.LATIN || script == Script.OTHER || script == Script.HAN || script == Script.KANA
                    || e.getValue() < SCRIPT_MAJORITY * total) {
                continue;
            }
            boolean unspaced = script == Script.THAI;
            if (unspaced ? e.getValue() < MIN_SCRIPT_CHARS : words(text).size() < MIN_WORDS) {
                return new ScriptGuess(null);
            }
            return new ScriptGuess(switch (script) {
                case CYRILLIC -> cyrillic(text);
                case GREEK -> "el";
                case ARABIC -> arabic(text);
                case HEBREW -> "he";
                case HANGUL -> "ko";
                case DEVANAGARI -> "hi";
                case THAI -> "th";
                default -> null;
            });
        }
        return null;
    }

    /** True when no script has a clear majority and non-Latin letters are a large share: no decision. */
    private static boolean scriptMixed(String text) {
        Map<Script, Integer> counts = letterCounts(text);
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        int latin = counts.getOrDefault(Script.LATIN, 0);
        return total > 0 && latin < SCRIPT_MAJORITY * total;
    }

    /** {@code uk} / {@code ru} only with letters unique to one of them, else the family. */
    private static String cyrillic(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        boolean ukrainian = lower.matches("(?s).*[іїєґ].*");
        boolean russian = lower.matches("(?s).*[ыэъё].*");
        if (ukrainian && !russian) {
            return "uk";
        }
        if (russian && !ukrainian) {
            return "ru";
        }
        return CYRILLIC;
    }

    /** Persian and Urdu have letters of their own; plain Arabic script is taken as Arabic. */
    private static String arabic(String text) {
        boolean urdu = text.matches("(?s).*[ٹڈڑںے].*");
        boolean persian = text.matches("(?s).*[پچژگ].*");
        if (urdu) {
            return "ur";
        }
        return persian ? "fa" : "ar";
    }

    // ------------------------------------------------------------------ latin

    private static void scoreLetters(String word, Map<String, Double> scores) {
        for (int i = 0; i < word.length(); i++) {
            String[] langs = LETTERS.get(word.charAt(i));
            if (langs != null) {
                double weight = langs.length == 1 ? 1.0 : 0.4;
                for (String lang : langs) {
                    scores.merge(lang, weight, Double::sum);
                }
            }
        }
    }

    private static String clean(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        return EMAIL.matcher(URL.matcher(text).replaceAll(" ")).replaceAll(" ");
    }

    /** Lower-cased words, with e-mail addresses and URLs removed first. Package-private for tests. */
    static List<String> words(String text) {
        String cleaned = clean(text);
        List<String> out = new ArrayList<>();
        Matcher m = WORD.matcher(cleaned.toLowerCase(Locale.ROOT));
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /** English display name for a code ({@code de} → German); the code itself when unknown. */
    public static String displayName(String code) {
        if (code == null) {
            return null;
        }
        String normalized = normalize(code);
        return NAMES.getOrDefault(normalized, code);
    }

    /**
     * Normalises a declared language value (state default): {@code de}, {@code de-CH}, {@code German}
     * → {@code de}; {@code nb} → {@code no}; unknown → the lower-cased value.
     */
    public static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (NAMES.containsKey(v)) {
            return v;
        }
        String base = v.split("[-_]")[0];
        base = ALIASES.getOrDefault(base, base);
        if (NAMES.containsKey(base)) {
            return base;
        }
        for (Map.Entry<String, String> e : NAMES.entrySet()) {
            if (e.getValue().equalsIgnoreCase(v)) {
                return e.getKey();
            }
        }
        return v;
    }
}
