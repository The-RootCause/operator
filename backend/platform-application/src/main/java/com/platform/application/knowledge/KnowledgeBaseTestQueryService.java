package com.platform.application.knowledge;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.apikey.ApiKeyService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.domain.KnowledgeBase;
import com.platform.domain.ModelConfig;
import com.platform.domain.SyncStatus;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.integration.ConnectionTests;
import com.platform.langchain4j.integration.RerankingContentRetriever;
import com.platform.langchain4j.retrieval.KnowledgeRetrieverFactory;
import com.platform.langchain4j.retrieval.RetrievalRelevance;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Backs both {@code POST /api/v1/knowledge-bases/{kbId}/test-query} (single KB) and
 * {@code POST /api/v1/environments/{envId}/knowledge-bases/test-query} (every published,
 * retrieval-enabled KB in an environment at once) — "test retrieval as a chat", per the feature
 * request: embed the given query text against a KB's configured embedding model and run it
 * through the exact same {@link KnowledgeRetrieverFactory} retrieval path {@code
 * AgentAssemblerImpl} uses for a real chat turn, returning the matched chunks with their
 * similarity score and originating source — <b>no chat/generation model call at all</b>, since
 * this tests retrieval quality specifically, not the final answer a full agent turn would
 * produce. Mirrors {@code ToolTestRunService}/{@code ModelConnectionTestService}'s shape: resolve
 * real config, decrypt the real API key, build a real client, run it once, return a structured
 * result — nothing here is simulated.
 *
 * <p><b>Cross-KB ranking</b>: {@link #queryEnvironment} deliberately does <em>not</em> flatten
 * every KB's matches into one score-sorted list unconditionally — two KBs embedded with different
 * models live in different, mutually incomparable vector spaces, so their raw similarity scores
 * are not on the same scale and a naive merged sort would misrepresent relevance. Each KB's own
 * matches are always returned grouped (labeled with that KB's id/slug), and a single flat
 * {@code combinedRanking} is populated <em>only</em> when every KB that actually produced results
 * shares the exact same {@code embeddingModelConfigId} (see {@code scoresComparableAcrossKnowledgeBases}).
 *
 * <p><b>Same pipeline as the chat turn</b>: {@link #queryEnvironment} retrieves each KB through
 * {@link KnowledgeRetrievalService#retriever} with {@link KnowledgeRetrievalService#settings} — the
 * exact calls {@code TurnContextAssembler} makes — so a KB's configured reranker is applied and each
 * match carries its {@code rerankScore}. With a reranker, scores in {@code combinedRanking} are still
 * the vector similarity, and the per-KB order is the reranked order.
 */
@Service
public class KnowledgeBaseTestQueryService {

    private static final int DEFAULT_MAX_RESULTS = 5;

    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final ApiKeyService apiKeyService;

    /**
     * Per-environment key resolution for language-model connections (see
     * {@code ModelCredentialResolver}). Optional: when absent the legacy {@code api_keys} decrypt
     * path is used.
     */
    private final ObjectProvider<ModelCredentialResolver> modelCredentialResolver;

    private String resolveEmbeddingKey(ModelConfigEntity modelConfigEntity, UUID environmentId) {
        ModelCredentialResolver resolver = modelCredentialResolver.getIfAvailable();
        if (resolver != null) {
            return resolver.resolveApiKey(modelConfigEntity, environmentId);
        }
        return modelConfigEntity.getApiKeyId() != null ? apiKeyService.decrypt(modelConfigEntity.getApiKeyId()) : "";
    }
    private final EmbeddingModelFactory embeddingModelFactory;
    private final KnowledgeRetrieverFactory knowledgeRetrieverFactory;
    private final DataSource dataSource;
    private final KnowledgeRetrievalService knowledgeRetrievalService;

    public KnowledgeBaseTestQueryService(
            KnowledgeBaseRepository knowledgeBaseRepository,
            ModelConfigRepository modelConfigRepository,
            ApiKeyService apiKeyService,
            EmbeddingModelFactory embeddingModelFactory,
            KnowledgeRetrieverFactory knowledgeRetrieverFactory,
            DataSource dataSource,
            KnowledgeRetrievalService knowledgeRetrievalService,
            ObjectProvider<ModelCredentialResolver> modelCredentialResolver) {
        this.modelCredentialResolver = modelCredentialResolver;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.apiKeyService = apiKeyService;
        this.embeddingModelFactory = embeddingModelFactory;
        this.knowledgeRetrieverFactory = knowledgeRetrieverFactory;
        this.dataSource = dataSource;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
    }

    /** {@code score} = vector similarity; {@code rerankScore} = re-ranker score (null when not re-ranked). */
    /**
     * {@code relevance}: normalised 0..1 relevance (re-rank relevance when re-ranked, else the
     * pre-fusion relevance — docs/retrieval.md); {@code retrievalSource}: {@code vector},
     * {@code keyword} or {@code vector+keyword} (hybrid).
     */
    public record TestQueryMatch(String text, Double score, UUID sourceId, String sourceUri, Double rerankScore,
                                 Double relevance, String retrievalSource, Double rrfScore) {
    }

    /**
     * {@code matches} is the final list (reranked when a reranker applied). {@code before}/{@code after}
     * are only filled when {@code compare: true} and a reranker applied: vector order
     * ({@code rerankCandidates}) vs. reranked order ({@code rerankKeepTop}), each with scores.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TestQueryResult(String query, int maxResults, List<TestQueryMatch> matches,
                                  UUID rerankerId, Boolean reranked, List<TestQueryMatch> before, List<TestQueryMatch> after,
                                  String rerankError, UUID llmRerankModelConfigId, Boolean weakHit) {
    }

    /**
     * Weak hit of a test result, judged like the runtime: nothing came back, or the best normalised
     * relevance is below the KB's {@code weakHitThreshold}. Null when no match carries a relevance.
     */
    static Boolean weakHit(List<TestQueryMatch> matches, double threshold) {
        if (matches == null || matches.isEmpty()) {
            return Boolean.TRUE;
        }
        Double best = matches.stream().map(TestQueryMatch::relevance).filter(Objects::nonNull)
                .max(Double::compare).orElse(null);
        return best == null ? null : best < threshold;
    }

    /** Single-KB test-query — unchanged behavior/error contract from before {@code queryEnvironment} existed. */
    public TestQueryResult query(UUID kbId, String queryText, Integer maxResultsOverride) {
        return query(kbId, queryText, maxResultsOverride, null, false);
    }

    /**
     * @param rerankerOverride {@code null} = the KB's own re-ranker setting, a re-ranker id = try that
     *                         one, {@code "none"} = force plain vector retrieval
     * @param compare          also return {@code before} (vector order) and {@code after} (re-ranked)
     */
    public TestQueryResult query(UUID kbId, String queryText, Integer maxResultsOverride, String rerankerOverride, boolean compare) {
        requireQuery(queryText);
        KnowledgeBaseEntity kbEntity = knowledgeBaseRepository.findById(kbId)
                .orElseThrow(() -> new IllegalArgumentException("Knowledge base not found: " + kbId));
        if (kbEntity.getEmbeddingModelConfigId() == null) {
            throw new IllegalArgumentException("Knowledge base has no embedding model configured");
        }
        boolean forceNone = RetrievalSettingsResolver.NONE.equalsIgnoreCase(rerankerOverride);
        boolean capped = maxResultsOverride != null && maxResultsOverride > 0;
        RetrievalSettings settings = knowledgeRetrievalService.settings(kbEntity, null);
        UUID rerankerId = forceNone ? null : rerankerOverride != null && !rerankerOverride.isBlank()
                ? parseRerankerId(rerankerOverride) : settings.rerankerId();
        // The KB's LLM re-ranker applies when no reranker connection is in play (same as a chat turn).
        UUID llmRerank = forceNone || rerankerId != null ? null : settings.llmRerankModelConfigId();
        if (rerankerId == null && llmRerank == null) {
            settings = copy(settings, capped ? maxResultsOverride : settings.topK(), settings.minScore(), null,
                    settings.rerankCandidates(), settings.rerankKeepTop(), settings.rerankMinScore(), null);
            List<TestQueryMatch> matches = retrieveMatches(kbEntity, queryText, settings);
            return new TestQueryResult(queryText, settings.topK(), matches, null, false, null, null, null, null,
                    weakHit(matches, settings.weakHitThreshold()));
        }
        if (rerankerId != null) {
            ensureRerankerInSameProject(kbEntity, rerankerId);
            // Re-resolve with this reranker's own defaults (candidates / keepTop / minScore).
            ObjectNode override = JsonNodeFactory.instance.objectNode().put("rerankerId", rerankerId.toString());
            settings = knowledgeRetrievalService.settings(kbEntity, override);
        }
        settings = copy(settings, settings.topK(), settings.minScore(), rerankerId, settings.rerankCandidates(),
                capped ? Math.min(settings.rerankKeepTop(), maxResultsOverride) : settings.rerankKeepTop(),
                settings.rerankMinScore(), llmRerank);
        int maxResults = settings.rerankKeepTop();
        EmbeddingModel embeddingModel = embeddingModelFor(kbEntity);
        requireIndexed(kbEntity);
        Query query = Query.from(queryText);
        // Candidates exactly like the runtime's re-rank input: hybrid when the KB is, no vector cut-off.
        RetrievalSettings candidateSettings = copy(settings, settings.rerankCandidates(), 0.0, null,
                settings.rerankCandidates(), settings.rerankKeepTop(), null, null);
        List<Content> candidates = knowledgeRetrievalService.vectorRetriever(kbEntity, embeddingModel, candidateSettings).retrieve(query);
        List<TestQueryMatch> before = candidates.stream().map(this::toMatch).toList();
        List<TestQueryMatch> after;
        try {
            ScoringModel scoringModel = knowledgeRetrievalService.scoringModel(settings, kbEntity.getEnvironmentId());
            if (scoringModel == null) {
                throw new IllegalStateException("the LLM re-ranker's model isn't a usable chat model in this environment");
            }
            ContentRetriever fixed = q -> candidates;
            // Same ReRankingContentAggregator wiring as the runtime, but errors surface (no silent fallback;
            // the LLM re-ranker itself keeps retrieval order on a model error, as at runtime).
            List<Content> reranked = candidates.isEmpty() ? List.of() : RerankingContentRetriever
                    .withRerankRelevance(ReRankingContentAggregator.builder()
                            .scoringModel(scoringModel)
                            .minScore(settings.rerankMinScore())
                            .maxResults(settings.rerankKeepTop())
                            .build()
                            .aggregate(Map.of(query, List.of(fixed.retrieve(query)))));
            after = reranked.stream().map(this::toMatch).toList();
        } catch (RuntimeException e) {
            String message = ConnectionTests.describe("Reranker", e);
            return new TestQueryResult(queryText, maxResults, before, rerankerId, false,
                    compare ? before : null, compare ? List.of() : null, message, llmRerank,
                    weakHit(before, settings.weakHitThreshold()));
        }
        return new TestQueryResult(queryText, maxResults, after, rerankerId, true,
                compare ? before : null, compare ? after : null, null, llmRerank, weakHit(after, settings.weakHitThreshold()));
    }

    /** {@code s} with the counts / re-rankers replaced; mode, relevance floor, language and weak-hit threshold kept. */
    static RetrievalSettings copy(RetrievalSettings s, int topK,
                                                                double minScore, UUID rerankerId, int candidates, int keepTop,
                                                                Double rerankMinScore, UUID llmRerank) {
        return new RetrievalSettings(topK, minScore, rerankerId, candidates, keepTop, rerankMinScore,
                s.mode(), s.minRelevance(), llmRerank, s.keywordLanguage(), s.weakHitThreshold());
    }

    private static UUID parseRerankerId(String raw) {
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("rerankerId must be a UUID or \"none\"");
        }
    }

    /**
     * Vector candidates for {@code question} from the KB's own store + embedding model (no reranking,
     * no min-score cut-off) — the "before" list of the reranker draft test (contract v2 §2).
     */
    public List<Content> vectorCandidates(KnowledgeBaseEntity kbEntity, String question, int candidates) {
        if (kbEntity.getEmbeddingModelConfigId() == null) {
            throw new IllegalArgumentException("Knowledge base has no embedding model configured");
        }
        requireIndexed(kbEntity);
        EmbeddingModel embeddingModel = embeddingModelFor(kbEntity);
        RetrievalSettings settings =
                new RetrievalSettings(candidates, 0.0, null, candidates, candidates, null,
                        RetrievalSettings.MODE_VECTOR, null, null, null,
                        RetrievalSettings.DEFAULT_WEAK_HIT_THRESHOLD);
        if (kbEntity.getVectorDatabaseId() != null) {
            return knowledgeRetrievalService.vectorRetriever(kbEntity, embeddingModel, settings).retrieve(Query.from(question));
        }
        KnowledgeBase knowledgeBase = toDomainKnowledgeBase(kbEntity, candidates, 0.0);
        return knowledgeRetrievalService.liveSourcesOnly(kbEntity, knowledgeRetrieverFactory.retrieverFor(knowledgeBase, dataSource, embeddingModel))
                .retrieve(Query.from(question));
    }

    private void ensureRerankerInSameProject(KnowledgeBaseEntity kb, UUID rerankerId) {
        // Body-scoped id: never let a test query use (and decrypt) another project's re-ranker.
        if (!knowledgeRetrievalService.rerankerBelongsToKbProject(kb, rerankerId)) {
            throw new IllegalArgumentException("rerankerId does not reference a re-ranker in this knowledge base's project");
        }
    }

    /** One match within {@link EnvironmentTestQueryResult}, labeled with the KB it came from. */
    public record EnvironmentQueryMatch(
            String text, Double score, UUID sourceId, String sourceUri, UUID knowledgeBaseId, String knowledgeBaseSlug,
            Double rerankScore, Double relevance, String retrievalSource, Double rrfScore) {
    }

    /**
     * One queried KB's own results — {@code matches} is empty and {@code error} is set when this
     * specific KB's retrieval failed (e.g. its embedding provider is unreachable, or it was
     * marked published/embedding-enabled but has never actually been indexed); one KB failing
     * never fails the whole environment-wide call, mirroring the batch-source-creation and
     * per-source-reindex "isolate failures per item" convention already used elsewhere in this
     * service layer.
     */
    public record KnowledgeBaseQueryGroup(
            UUID knowledgeBaseId, String knowledgeBaseSlug, UUID embeddingModelConfigId,
            List<EnvironmentQueryMatch> matches, String error, UUID rerankerId, UUID llmRerankModelConfigId, Boolean weakHit) {
    }

    /**
     * @param knowledgeBasesQueried how many KBs qualified (published + an embedding model
     *                              configured) and were actually attempted — including any that
     *                              then failed and show up in {@code byKnowledgeBase} with an
     *                              {@code error} instead of matches.
     * @param scoresComparableAcrossKnowledgeBases true only when every KB that returned at least
     *                              one match shares the same {@code embeddingModelConfigId} — see
     *                              class javadoc. When false, {@code combinedRanking} is empty;
     *                              use {@code byKnowledgeBase} instead.
     * @param combinedRanking a single flat, score-sorted (desc) ranking across every qualifying
     *                        KB's matches, truncated to {@code maxResultsPerKnowledgeBase} —
     *                        populated only when {@code scoresComparableAcrossKnowledgeBases}.
     */
    public record EnvironmentTestQueryResult(
            String query,
            int maxResultsPerKnowledgeBase,
            int knowledgeBasesQueried,
            boolean scoresComparableAcrossKnowledgeBases,
            List<EnvironmentQueryMatch> combinedRanking,
            List<KnowledgeBaseQueryGroup> byKnowledgeBase) {
    }

    /**
     * Runs {@code queryText} against every KB in {@code environmentId} with {@code syncStatus ==
     * CLEAN} (published/live — DIRTY/CONFLICT KBs are drafts, skipped, same convention as the
     * Project Overview status work) <b>and</b> a real {@code embeddingModelConfigId} set
     * (retrieval-disabled KBs are skipped — nothing to query). See class javadoc for the
     * cross-KB-ranking handling.
     */
    public EnvironmentTestQueryResult queryEnvironment(UUID environmentId, String queryText, Integer maxResultsOverride) {
        requireQuery(queryText);
        boolean overridden = maxResultsOverride != null && maxResultsOverride > 0;
        int maxResults = resolveMaxResults(maxResultsOverride);

        List<KnowledgeBaseEntity> qualifying = knowledgeBaseRepository.findByEnvironmentId(environmentId).stream()
                .filter(kb -> kb.getSyncStatus() == SyncStatus.CLEAN && kb.getEmbeddingModelConfigId() != null)
                .toList();

        List<KnowledgeBaseQueryGroup> groups = new ArrayList<>();
        List<EnvironmentQueryMatch> allSuccessfulMatches = new ArrayList<>();
        Set<UUID> embeddingModelConfigIdsWithResults = new LinkedHashSet<>();
        // Reranker per KB that returned results (null = vector order); a combined ranking needs one.
        Set<Optional<UUID>> rerankersWithResults = new LinkedHashSet<>();

        int largestEffective = 0;
        for (KnowledgeBaseEntity kb : qualifying) {
            UUID rerankerId = null;
            try {
                // The exact retrieval pipeline of a chat turn (TurnContextAssembler →
                // KnowledgeRetrievalService.settings + retriever): the KB's own settings, its
                // configured reranker included. This used to run a vector-only retriever with
                // rerankerId forced to null, so a KB with a reranker showed topK un-reranked matches
                // while the agent only ever got rerankKeepTop reranked ones.
                RetrievalSettings settings =
                        runtimeSettings(kb, overridden ? maxResultsOverride : null);
                rerankerId = settings.rerankerId();
                UUID llmRerank = settings.llmRerankModelConfigId();
                largestEffective = Math.max(largestEffective, effectiveCount(settings));
                List<TestQueryMatch> matches = retrieveRuntime(kb, queryText, settings);
                List<EnvironmentQueryMatch> envMatches = matches.stream()
                        .map(m -> new EnvironmentQueryMatch(m.text(), m.score(), m.sourceId(), m.sourceUri(), kb.getId(), kb.getSlug(),
                                m.rerankScore(), m.relevance(), m.retrievalSource(), m.rrfScore()))
                        .toList();
                groups.add(new KnowledgeBaseQueryGroup(kb.getId(), kb.getSlug(), kb.getEmbeddingModelConfigId(), envMatches, null, rerankerId,
                        llmRerank, weakHit(matches, settings.weakHitThreshold())));
                allSuccessfulMatches.addAll(envMatches);
                embeddingModelConfigIdsWithResults.add(kb.getEmbeddingModelConfigId());
                rerankersWithResults.add(Optional.ofNullable(rerankerId != null ? rerankerId : llmRerank));
            } catch (RuntimeException e) {
                groups.add(new KnowledgeBaseQueryGroup(kb.getId(), kb.getSlug(), kb.getEmbeddingModelConfigId(), List.of(), e.getMessage(),
                        rerankerId, null, null));
            }
        }
        if (!overridden && largestEffective > 0) {
            // Without an explicit override each KB answers with ITS OWN effective count (topK,
            // or rerankKeepTop when reranked), the same RetrievalSettingsResolver chain the chat turn uses.
            maxResults = largestEffective;
        }

        // Only comparable (and thus safe to flatten into one ranking) when every KB that actually
        // produced results shares the exact same embedding model — different models embed into
        // different, mutually incomparable vector spaces, so their raw scores are not on the same
        // scale (see class javadoc). Zero successful KBs is trivially "not comparable" too (nothing
        // to rank).
        // Reranked KBs are ordered by their reranker's score, so they're only comparable with KBs
        // reranked by the same reranker (and plain-vector KBs only with each other).
        boolean comparable = embeddingModelConfigIdsWithResults.size() == 1 && rerankersWithResults.size() == 1;
        boolean rerankedRanking = comparable && rerankersWithResults.iterator().next().isPresent();
        List<EnvironmentQueryMatch> combinedRanking = comparable
                ? allSuccessfulMatches.stream()
                        .sorted(Comparator.comparing(rerankedRanking ? EnvironmentQueryMatch::rerankScore : EnvironmentQueryMatch::score,
                                Comparator.nullsLast(Comparator.reverseOrder())))
                        .limit(maxResults)
                        .toList()
                : List.of();

        return new EnvironmentTestQueryResult(queryText, maxResults, qualifying.size(), comparable, combinedRanking, groups);
    }

    private void requireIndexed(KnowledgeBaseEntity kbEntity) {
        if (KnowledgeRetrievalService.isNotIndexed(kbEntity)) {
            throw new IllegalArgumentException(kbEntity.isNeedsReindex()
                    ? "Knowledge base's vector database changed — run a reindex first"
                    : "Knowledge base has not been indexed yet — run a reindex first");
        }
    }

    private EmbeddingModel embeddingModelFor(KnowledgeBaseEntity kbEntity) {
        ModelConfigEntity modelConfigEntity = modelConfigRepository.findById(kbEntity.getEmbeddingModelConfigId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Configured embedding model config no longer exists: " + kbEntity.getEmbeddingModelConfigId()));
        String decryptedApiKey = resolveEmbeddingKey(modelConfigEntity, kbEntity.getEnvironmentId());
        return embeddingModelFactory.createEmbeddingModel(toDomainModelConfig(modelConfigEntity), decryptedApiKey);
    }

    /** Vector retrieval with the given settings (re-ranking is applied by the caller when needed). */
    private List<TestQueryMatch> retrieveMatches(KnowledgeBaseEntity kbEntity, String queryText,
                                                 RetrievalSettings settings) {
        requireIndexed(kbEntity);
        if (kbEntity.getVectorDatabaseId() != null || settings.hybrid() || settings.minRelevance() != null) {
            ContentRetriever retriever = knowledgeRetrievalService.vectorRetriever(kbEntity, embeddingModelFor(kbEntity), settings);
            return retriever.retrieve(Query.from(queryText)).stream().map(this::toMatch).toList();
        }
        int maxResults = settings.topK();
        ModelConfigEntity modelConfigEntity = modelConfigRepository.findById(kbEntity.getEmbeddingModelConfigId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Configured embedding model config no longer exists: " + kbEntity.getEmbeddingModelConfigId()));

        String decryptedApiKey = resolveEmbeddingKey(modelConfigEntity, kbEntity.getEnvironmentId());
        EmbeddingModel embeddingModel =
                embeddingModelFactory.createEmbeddingModel(toDomainModelConfig(modelConfigEntity), decryptedApiKey);

        KnowledgeBase knowledgeBase = toDomainKnowledgeBase(kbEntity, maxResults, settings.minScore());

        ContentRetriever retriever = knowledgeRetrievalService.liveSourcesOnly(kbEntity,
                knowledgeRetrieverFactory.retrieverFor(knowledgeBase, dataSource, embeddingModel));
        List<Content> contents = retriever.retrieve(Query.from(queryText));

        return contents.stream().map(this::toMatch).toList();
    }

    private static void requireQuery(String queryText) {
        if (queryText == null || queryText.isBlank()) {
            throw new IllegalArgumentException("query is required");
        }
    }

    /**
     * The KB's runtime retrieval settings (no agent override — the environment test has no agent),
     * with an explicit {@code maxResults} override capping both the vector topK and, when reranking,
     * the reranked keep-top (same capping as the single-KB endpoint).
     */
    private RetrievalSettings runtimeSettings(KnowledgeBaseEntity kb, Integer maxResultsOverride) {
        RetrievalSettings settings = knowledgeRetrievalService.settings(kb, null);
        if (maxResultsOverride == null) {
            return settings;
        }
        return copy(settings, maxResultsOverride, settings.minScore(), settings.rerankerId(), settings.rerankCandidates(),
                Math.min(settings.rerankKeepTop(), maxResultsOverride), settings.rerankMinScore(), settings.llmRerankModelConfigId());
    }

    /** How many matches the runtime hands the agent: rerankKeepTop when a reranker applies, else topK. */
    private static int effectiveCount(RetrievalSettings settings) {
        return settings.reranks() ? settings.rerankKeepTop() : settings.topK();
    }

    /** {@link KnowledgeRetrievalService#retriever} — the chat turn's retriever, reranking included. */
    private List<TestQueryMatch> retrieveRuntime(KnowledgeBaseEntity kb, String queryText,
                                                 RetrievalSettings settings) {
        requireIndexed(kb);
        ContentRetriever retriever = knowledgeRetrievalService.retriever(kb, embeddingModelFor(kb), settings);
        return retriever.retrieve(Query.from(queryText)).stream().map(this::toMatch).toList();
    }

    private static int resolveMaxResults(Integer override) {
        return override != null && override > 0 ? override : DEFAULT_MAX_RESULTS;
    }

    private TestQueryMatch toMatch(Content content) {
        TextSegment segment = content.textSegment();
        Metadata metadata = segment.metadata();
        Object rawScore = content.metadata() == null ? null : content.metadata().get(ContentMetadata.SCORE);
        Double score = rawScore instanceof Number number ? number.doubleValue() : null;
        Object rawRerank = content.metadata() == null ? null : content.metadata().get(ContentMetadata.RERANKED_SCORE);
        Double rerankScore = rawRerank instanceof Number number ? number.doubleValue() : null;
        UUID sourceId = null;
        String sourceIdRaw = metadata == null ? null : metadata.getString("sourceId");
        if (sourceIdRaw != null) {
            try {
                sourceId = UUID.fromString(sourceIdRaw);
            } catch (IllegalArgumentException ignored) {
                // Defensive only — sourceId is always a real UUID string when set by
                // KnowledgeIngestionService; leave null rather than fail the whole query over it.
            }
        }
        String sourceUri = metadata == null ? null : metadata.getString("sourceUri");
        return new TestQueryMatch(segment.text(), score, sourceId, sourceUri, rerankScore,
                RetrievalRelevance.finalRelevance(content),
                metadata == null ? null : metadata.getString(RetrievalRelevance.SOURCE),
                RetrievalRelevance.segmentDouble(content, RetrievalRelevance.RRF_SCORE));
    }

    /**
     * {@code KnowledgeRetrieverFactory.retrieverFor} reads {@code maxResults}/{@code minScore}
     * from {@code chunkingConfig} — this KB's own chunking config isn't consulted directly here
     * (Jackson isn't wired into this class), so a minimal domain {@link KnowledgeBase} carrying
     * only what the retriever factory actually needs (dimension comes from the embedding model,
     * not this record) is built by hand, with {@code maxResults} always present so a caller's
     * override is honored even when the KB's own persisted chunking config already sets one.
     */
    private static KnowledgeBase toDomainKnowledgeBase(KnowledgeBaseEntity entity, int maxResults, double minScore) {
        ObjectNode chunkingConfig = JsonNodeFactory.instance.objectNode();
        if (entity.getChunkingConfig() != null && entity.getChunkingConfig().isObject()) {
            chunkingConfig.setAll((ObjectNode) entity.getChunkingConfig());
        }
        chunkingConfig.put("maxResults", maxResults);
        // Effective minScore (KB retrieval.minScore → chunking.minScore → 0.6), read back by the
        // legacy built-in retrieverFor(KnowledgeBase, DataSource, EmbeddingModel) path.
        chunkingConfig.put("minScore", minScore);
        return new KnowledgeBase(
                entity.getId(), entity.getEnvironmentId(), entity.getSlug(), entity.getFilePath(),
                entity.getEmbeddingModelConfigId(), chunkingConfig, entity.getVectorStoreRef(),
                entity.getSourceCommitSha(), entity.getSourceBlobSha(), entity.getSyncStatus(), entity.getUpdatedAt(),
                entity.getLastRefreshedAt(), entity.getEmbeddingDimension(),
                entity.getVectorDatabaseId(), entity.getRetrievalConfig(), entity.isNeedsReindex(), null);
    }

    private static ModelConfig toDomainModelConfig(ModelConfigEntity entity) {
        return new ModelConfig(entity.getId(), entity.getProjectId(), entity.getProvider(),
                entity.getModelName(), entity.getParams(), entity.getApiKeyId(),
                entity.getFallbackModelConfigId(), entity.getMaxRetries(), entity.getRetryInitialDelayMs(),
                entity.getRetryBackoffMultiplier());
    }
}
