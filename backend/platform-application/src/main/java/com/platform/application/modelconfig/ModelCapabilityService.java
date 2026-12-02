package com.platform.application.modelconfig;

import com.platform.domain.Provider;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Static, best-effort rule table answering "which {@code ModelConfig.params()} knobs does this
 * provider/model actually accept" — backs {@code GET /api/v1/model-capabilities}
 * ({@code ModelConfigController}), a small, fully additive sibling to that controller's existing
 * {@code GET /api/v1/providers} static catalog. Deliberately has zero persistence dependency (no
 * DB lookup, no {@code platform-persistence} import) — this is pure enum/string matching, so it's
 * trivial to keep {@code platform-api} isolated from the persistence layer per root
 * {@code CLAUDE.md}'s cross-cutting gotcha.
 *
 * <p><b>This table is NOT exhaustive and will need revisiting as new models ship.</b> Today it only
 * encodes one documented real-world constraint: OpenAI's reasoning-style models (the {@code o1}/
 * {@code o3}/{@code o4}/{@code gpt-5} families) reject the {@code temperature} parameter outright at
 * the real API level. Everything else defaults to "supports both" until a similar, actually-verified
 * constraint is found for another provider/model family — see {@code backend/CLAUDE.md}'s "Provider
 * coverage" section ({@code ChatModelFactoryImpl}) for what's otherwise documented about per-provider
 * behavior; no quirks are invented beyond what's confirmed there or here.
 */
@Service
public class ModelCapabilityService {

    /** OpenAI reasoning-model families that are documented to reject {@code temperature}. */
    private static final Pattern OPENAI_REASONING_MODEL_PREFIX =
            Pattern.compile("^(o1|o3|o4|gpt-5).*", Pattern.CASE_INSENSITIVE);

    public record ModelCapabilities(boolean supportsTemperature, boolean supportsMaxTokens) {
    }

    /**
     * Resolves capabilities for a provider/model pair. A missing/blank {@code modelName} is
     * handled gracefully — it just can't match any model-specific override, so the provider's
     * default (both {@code true}) is returned rather than a 400.
     */
    public ModelCapabilities resolve(Provider provider, String modelName) {
        boolean isOpenAiReasoningModel = provider == Provider.OPENAI && modelName != null
                && OPENAI_REASONING_MODEL_PREFIX.matcher(modelName.trim()).matches();
        return new ModelCapabilities(!isOpenAiReasoningModel, true);
    }

    // ---------------------------------------------------------------------------------------------
    // Model registry (language-model connections, contract v2 §1): kind / context window / embedding
    // dimensions / an APPROXIMATE list price used only for the wizard's "Test cost about $0.002".
    // Same caveat as the rule table above: best-effort, not exhaustive. Unknown models resolve to
    // kind CHAT (or EMBEDDING when the id says "embed") with null context/price — never an error.
    // Prices are USD per 1M tokens (input, output) and will drift; the API marks every cost
    // derived from them as approximate.
    // ---------------------------------------------------------------------------------------------

    /** {@code CHAT_TOOLS} | {@code CHAT} | {@code REASONING} | {@code EMBEDDING}. */
    public enum ModelKind { CHAT_TOOLS, CHAT, REASONING, EMBEDDING }

    /**
     * @param known                 whether a registry row matched (false = heuristic fallback)
     * @param contextTokens         context window, null when unknown
     * @param dimensions            embedding vector size (EMBEDDING only), null when unknown
     * @param inputUsdPerMillion    approximate list price, null when unknown
     * @param outputUsdPerMillion   approximate list price, null when unknown (and for embeddings)
     */
    public record ModelInfo(String modelId, ModelKind kind, Integer contextTokens, Integer dimensions,
                            Double inputUsdPerMillion, Double outputUsdPerMillion, boolean known) {

        public boolean supportsTools() {
            return kind == ModelKind.CHAT_TOOLS || kind == ModelKind.REASONING;
        }
    }

    private record Row(Pattern pattern, ModelKind kind, Integer context, Integer dims, Double in, Double out) {
    }

    private static Row row(String regex, ModelKind kind, Integer context, Integer dims, Double in, Double out) {
        return new Row(Pattern.compile(regex, Pattern.CASE_INSENSITIVE), kind, context, dims, in, out);
    }

    /** First match wins, so more specific prefixes come first. Matched against the normalized id. */
    private static final List<Row> REGISTRY = List.of(
            // OpenAI embeddings
            row("^text-embedding-3-large.*", ModelKind.EMBEDDING, 8191, 3072, 0.13, null),
            row("^text-embedding-3-small.*", ModelKind.EMBEDDING, 8191, 1536, 0.02, null),
            row("^text-embedding-ada-002.*", ModelKind.EMBEDDING, 8191, 1536, 0.10, null),
            // OpenAI chat / reasoning
            row("^gpt-4\\.1-nano.*", ModelKind.CHAT_TOOLS, 1_047_576, null, 0.10, 0.40),
            row("^gpt-4\\.1-mini.*", ModelKind.CHAT_TOOLS, 1_047_576, null, 0.40, 1.60),
            row("^gpt-4\\.1.*", ModelKind.CHAT_TOOLS, 1_047_576, null, 2.00, 8.00),
            row("^gpt-4o-mini.*", ModelKind.CHAT_TOOLS, 128_000, null, 0.15, 0.60),
            row("^gpt-4o.*", ModelKind.CHAT_TOOLS, 128_000, null, 2.50, 10.00),
            row("^gpt-4-turbo.*", ModelKind.CHAT_TOOLS, 128_000, null, 10.00, 30.00),
            row("^gpt-3\\.5-turbo.*", ModelKind.CHAT_TOOLS, 16_385, null, 0.50, 1.50),
            row("^gpt-5-nano.*", ModelKind.REASONING, 400_000, null, 0.05, 0.40),
            row("^gpt-5-mini.*", ModelKind.REASONING, 400_000, null, 0.25, 2.00),
            row("^gpt-5.*", ModelKind.REASONING, 400_000, null, 1.25, 10.00),
            row("^o4-mini.*", ModelKind.REASONING, 200_000, null, 1.10, 4.40),
            row("^o3-mini.*", ModelKind.REASONING, 200_000, null, 1.10, 4.40),
            row("^o3.*", ModelKind.REASONING, 200_000, null, 2.00, 8.00),
            row("^o1-mini.*", ModelKind.REASONING, 128_000, null, 1.10, 4.40),
            row("^o1.*", ModelKind.REASONING, 200_000, null, 15.00, 60.00),
            // Anthropic (also matches Bedrock ids once the vendor prefix is stripped)
            row("^claude-opus-4-[5-9].*", ModelKind.CHAT_TOOLS, 200_000, null, 5.00, 25.00),
            row("^claude-opus-4.*", ModelKind.CHAT_TOOLS, 200_000, null, 15.00, 75.00),
            row("^claude-sonnet-4.*", ModelKind.CHAT_TOOLS, 200_000, null, 3.00, 15.00),
            row("^claude-haiku-4.*", ModelKind.CHAT_TOOLS, 200_000, null, 1.00, 5.00),
            row("^claude-3-7-sonnet.*", ModelKind.CHAT_TOOLS, 200_000, null, 3.00, 15.00),
            row("^claude-3-5-sonnet.*", ModelKind.CHAT_TOOLS, 200_000, null, 3.00, 15.00),
            row("^claude-3-5-haiku.*", ModelKind.CHAT_TOOLS, 200_000, null, 0.80, 4.00),
            row("^claude-3-opus.*", ModelKind.CHAT_TOOLS, 200_000, null, 15.00, 75.00),
            row("^claude-3-haiku.*", ModelKind.CHAT_TOOLS, 200_000, null, 0.25, 1.25),
            // Google (Gemini API / Vertex AI)
            row("^gemini-embedding.*", ModelKind.EMBEDDING, 2_048, 3072, 0.15, null),
            row("^text-embedding-005.*|^text-embedding-004.*", ModelKind.EMBEDDING, 2_048, 768, 0.025, null),
            row("^text-multilingual-embedding.*", ModelKind.EMBEDDING, 2_048, 768, 0.025, null),
            row("^gemini-2\\.5-pro.*", ModelKind.REASONING, 1_048_576, null, 1.25, 10.00),
            row("^gemini-2\\.5-flash-lite.*", ModelKind.CHAT_TOOLS, 1_048_576, null, 0.10, 0.40),
            row("^gemini-2\\.5-flash.*", ModelKind.CHAT_TOOLS, 1_048_576, null, 0.30, 2.50),
            row("^gemini-2\\.0-flash.*", ModelKind.CHAT_TOOLS, 1_048_576, null, 0.10, 0.40),
            row("^gemini-3.*", ModelKind.REASONING, 1_048_576, null, 2.00, 12.00),
            row("^gemini-.*", ModelKind.CHAT_TOOLS, 1_048_576, null, null, null),
            // Mistral AI
            row("^mistral-embed.*", ModelKind.EMBEDDING, 8_192, 1024, 0.10, null),
            row("^codestral-embed.*", ModelKind.EMBEDDING, 8_192, 1536, 0.15, null),
            row("^mistral-large.*", ModelKind.CHAT_TOOLS, 128_000, null, 2.00, 6.00),
            row("^mistral-medium.*", ModelKind.CHAT_TOOLS, 128_000, null, 0.40, 2.00),
            row("^mistral-small.*", ModelKind.CHAT_TOOLS, 128_000, null, 0.10, 0.30),
            row("^magistral.*", ModelKind.REASONING, 128_000, null, 2.00, 5.00),
            row("^codestral.*", ModelKind.CHAT_TOOLS, 256_000, null, 0.30, 0.90),
            row("^ministral.*", ModelKind.CHAT_TOOLS, 128_000, null, 0.10, 0.10),
            // IBM watsonx (ids like "ibm/granite-3-8b-instruct" are normalized to the part after "/")
            row("^slate-.*|^granite-embedding.*", ModelKind.EMBEDDING, 512, 768, 0.10, null),
            row("^granite-.*", ModelKind.CHAT_TOOLS, 128_000, null, 0.20, 0.20),
            // DeepSeek
            row("^deepseek-reasoner.*", ModelKind.REASONING, 128_000, null, 0.55, 2.19),
            row("^deepseek-chat.*|^deepseek-v3.*", ModelKind.CHAT_TOOLS, 128_000, null, 0.27, 1.10),
            // Bedrock-native
            row("^titan-embed-text-v2.*", ModelKind.EMBEDDING, 8_192, 1024, 0.02, null),
            row("^titan-embed-text-v1.*", ModelKind.EMBEDDING, 8_192, 1536, 0.10, null),
            row("^titan-embed.*", ModelKind.EMBEDDING, 8_192, null, 0.02, null),
            row("^cohere\\.embed.*|^embed-(english|multilingual).*", ModelKind.EMBEDDING, 512, 1024, 0.10, null),
            row("^nova-pro.*", ModelKind.CHAT_TOOLS, 300_000, null, 0.80, 3.20),
            row("^nova-lite.*", ModelKind.CHAT_TOOLS, 300_000, null, 0.06, 0.24),
            row("^nova-micro.*", ModelKind.CHAT_TOOLS, 128_000, null, 0.035, 0.14),
            row("^titan-text.*", ModelKind.CHAT, 32_000, null, 0.50, 1.50),
            // Open-weight models typically served via Ollama / vLLM (self-hosted: price 0)
            row("^nomic-embed-text.*", ModelKind.EMBEDDING, 8_192, 768, 0.0, null),
            row("^mxbai-embed-large.*", ModelKind.EMBEDDING, 512, 1024, 0.0, null),
            row("^bge-m3.*", ModelKind.EMBEDDING, 8_192, 1024, 0.0, null),
            row("^all-minilm.*", ModelKind.EMBEDDING, 256, 384, 0.0, null),
            row("^(meta-)?llama-?3\\.[1-3].*|^llama3\\.[1-3].*", ModelKind.CHAT_TOOLS, 128_000, null, 0.0, 0.0),
            row("^qwen2\\.5.*|^qwen3.*", ModelKind.CHAT_TOOLS, 32_768, null, 0.0, 0.0),
            row("^mistral.*|^mixtral.*", ModelKind.CHAT_TOOLS, 32_768, null, 0.0, 0.0),
            row("^deepseek-r1.*", ModelKind.REASONING, 128_000, null, 0.0, 0.0),
            row("^gemma.*|^phi.*|^llama.*", ModelKind.CHAT, 8_192, null, 0.0, 0.0));

    /** Model ids that aren't text-generation or embedding models (images, audio, moderation, legacy completions). */
    private static final Pattern NON_TEXT_MODEL = Pattern.compile(
            "(dall-e|whisper|tts|moderation|davinci|babbage|gpt-image|realtime|audio|transcribe|computer-use|"
                    + "sora|stable-diffusion|canvas|image|rerank)", Pattern.CASE_INSENSITIVE);

    /**
     * Registry lookup for discovery enrichment, role validation and the draft-test cost estimate.
     * Bedrock ids are normalized ({@code us.anthropic.claude-sonnet-4-20250514-v1:0} →
     * {@code claude-sonnet-4-20250514}) and so are Ollama tags ({@code llama3.3:70b} →
     * {@code llama3.3}) before matching.
     */
    public ModelInfo describe(Provider provider, String modelId) {
        String normalized = normalize(modelId);
        for (Row r : REGISTRY) {
            if (r.pattern().matcher(normalized).matches()) {
                return new ModelInfo(modelId, r.kind(), r.context(), r.dims(), r.in(), r.out(), true);
            }
        }
        ModelKind kind = normalized.contains("embed") ? ModelKind.EMBEDDING : ModelKind.CHAT;
        return new ModelInfo(modelId, kind, null, null, null, null, false);
    }

    /**
     * Curated model ids for providers without a usable list-models API (Vertex AI publisher models).
     * The wizard shows these; any other model id the user types still works. Empty elsewhere.
     */
    public List<String> curatedModels(Provider provider) {
        if (provider == Provider.VERTEX_AI) {
            return List.of("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash",
                    "gemini-embedding-001", "text-embedding-005", "text-multilingual-embedding-002");
        }
        return List.of();
    }

    /** Ranked preferences for the wizard's default selection: best chat model, best embedding model. */
    private static final List<String> SUGGESTED_CHAT = List.of("gpt-4.1", "claude-sonnet-4-5", "claude-sonnet-4",
            "gemini-2.5-flash", "mistral-large", "llama3.3", "llama-3.3", "qwen2.5", "granite-3", "deepseek-chat", "gpt-4o");
    private static final List<String> SUGGESTED_EMBEDDING = List.of("text-embedding-3-large", "text-embedding-3-small",
            "gemini-embedding", "text-embedding-005", "titan-embed-text-v2", "mistral-embed", "nomic-embed-text",
            "mxbai-embed-large", "slate-");

    /**
     * At most one chat id and one embedding id out of {@code ids} to pre-select in the wizard
     * ({@code suggested: true} on discover): the best-ranked registry preference that's present,
     * with the shortest id winning ties so that {@code gpt-4.1} beats {@code gpt-4.1-mini}.
     */
    public Set<String> suggest(List<String> ids) {
        Set<String> out = new HashSet<>();
        pick(ids, SUGGESTED_CHAT).ifPresent(out::add);
        pick(ids, SUGGESTED_EMBEDDING).ifPresent(out::add);
        return out;
    }

    private static Optional<String> pick(List<String> ids, List<String> preferences) {
        for (String preference : preferences) {
            Optional<String> hit = ids.stream()
                    .filter(id -> normalize(id).startsWith(preference))
                    .min(Comparator.comparingInt(String::length));
            if (hit.isPresent()) {
                return hit;
            }
        }
        return Optional.empty();
    }

    /** False for image/audio/moderation/legacy-completion ids, which discovery hides from the wizard. */
    public boolean isLanguageModel(String modelId) {
        return modelId != null && !NON_TEXT_MODEL.matcher(modelId).find();
    }

    static String normalize(String modelId) {
        if (modelId == null) {
            return "";
        }
        String s = modelId.trim().toLowerCase(Locale.ROOT);
        // Bedrock: optional geo prefix ("us.", "eu.", "apac.", "global.") + vendor prefix.
        s = s.replaceFirst("^(us|eu|apac|global|us-gov)\\.", "");
        s = s.replaceFirst("^(anthropic|amazon|meta|mistral|ai21|cohere\\.(?=command)|deepseek|qwen)\\.", "");
        int colon = s.indexOf(':');                     // Ollama tag "llama3.3:70b", Bedrock "…-v2:0"
        if (colon > 0) {
            s = s.substring(0, colon);
        }
        int slash = s.lastIndexOf('/');                 // "meta-llama/Llama-3.3-70B" style ids
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        return s;
    }
}
