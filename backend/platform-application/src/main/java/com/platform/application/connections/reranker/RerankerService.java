package com.platform.application.connections.reranker;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.connections.vectordb.VectorDatabaseFields;
import com.platform.application.integration.ConflictException;
import com.platform.application.connections.ConnectionSummary;
import com.platform.application.connections.ConnectionSummaryProvider;
import com.platform.application.connections.ConnectionSupport;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.ConnectionsCatalog;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.connections.CredentialStatus;
import com.platform.application.connections.EnvironmentAvailability;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.knowledge.KnowledgeBaseTestQueryService;
import com.platform.application.knowledge.KnowledgeRetrievalService;
import com.platform.application.knowledge.RetrievalSettingsResolver;
import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.langchain4j.integration.ConnectionTests;
import com.platform.langchain4j.integration.EmbeddingStoreFactoryImpl;
import com.platform.langchain4j.integration.ScoringModelFactory;
import com.platform.langchain4j.integration.ScoringModelFactoryImpl;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.RerankerConnectionEntity;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.RerankerConnectionRepository;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.query.Query;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reranker connections (contract v2 §2): validation, the before/after draft test
 * against a real KB, CRUD (saves need a passing {@code testRunId}), "attach to KBs" (sets each KB's
 * {@code retrieval.rerankerId} through the normal git-backed KB change), the catalog-page summary,
 * and runtime specs ({@link #spec}: credential resolved in the KB's environment).
 */
@Service
public class RerankerService implements ConnectionSummaryProvider {

    public record UsageRef(String type, UUID knowledgeBaseId, UUID environmentId, String slug, UUID agentId, String agentSlug) {
    }

    public record RerankerView(UUID id, UUID projectId, String provider, String name, String slug, String credentialRef,
                               String model, int candidates, int keepTop, Double minScore, Map<String, Object> config,
                               List<EnvironmentAvailability> environments, List<UsageRef> usedBy, ConnectionSummary.LastTest lastTest,
                               Instant createdAt, Instant updatedAt, List<String> warnings) {
    }

    public record Passage(int rank, String title, String source, double score, String chunkId, Integer movedBy) {
    }

    public record Dropped(String title, String source, double score, String reason) {
    }

    public record KbInfo(UUID id, String name, int docCount) {
    }

    public record TestResponse(String testRunId, boolean passed, int rerankedCount, long latencyMs, KbInfo knowledgeBase,
                               List<Passage> before, List<Passage> after, List<Dropped> dropped, String summary,
                               String message, String keyHint) {
    }

    private record Validated(RerankerProvider provider, String model, int candidates, int keepTop, Double minScore,
                             Map<String, Object> config) {
    }

    private final RerankerConnectionRepository repository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KbSourceRepository kbSourceRepository;
    private final EnvironmentRepository environmentRepository;
    private final AgentKnowledgeBaseLinkRepository linkRepository;
    private final AgentRepository agentRepository;
    private final CredentialRefResolver credentials;
    private final TestRunRegistry testRuns;
    private final ConnectionsCatalog catalog;
    private final ConnectionSupport support;
    private final ScoringModelFactory scoringModelFactory;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final KnowledgeBaseTestQueryService knowledgeBaseTestQueryService;
    private final GitChangeProposalService gitChangeProposalService;
    private final ObjectMapper objectMapper;

    public RerankerService(RerankerConnectionRepository repository, KnowledgeBaseRepository knowledgeBaseRepository,
                           KbSourceRepository kbSourceRepository, EnvironmentRepository environmentRepository,
                           AgentKnowledgeBaseLinkRepository linkRepository, AgentRepository agentRepository,
                           CredentialRefResolver credentials, TestRunRegistry testRuns, ConnectionsCatalog catalog,
                           ConnectionSupport support, ScoringModelFactory scoringModelFactory,
                           @Lazy KnowledgeRetrievalService knowledgeRetrievalService,
                           @Lazy KnowledgeBaseTestQueryService knowledgeBaseTestQueryService,
                           @Lazy GitChangeProposalService gitChangeProposalService, ObjectMapper objectMapper) {
        this.repository = repository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.kbSourceRepository = kbSourceRepository;
        this.environmentRepository = environmentRepository;
        this.linkRepository = linkRepository;
        this.agentRepository = agentRepository;
        this.credentials = credentials;
        this.testRuns = testRuns;
        this.catalog = catalog;
        this.support = support;
        this.scoringModelFactory = scoringModelFactory;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.knowledgeBaseTestQueryService = knowledgeBaseTestQueryService;
        this.gitChangeProposalService = gitChangeProposalService;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ validation

    private Validated validate(RerankerPayload p) {
        if (p == null || p.provider() == null) {
            throw new IllegalArgumentException("provider is required");
        }
        String providerName = p.provider().trim().toUpperCase(Locale.ROOT);
        catalog.requireAvailable(ConnectionType.RERANKER, providerName);
        RerankerProvider provider = RerankerProvider.valueOf(providerName);
        CredentialRefResolver.validate(p.credentialRef());
        if (p.secretValue() != null && !p.secretValue().isBlank() && (p.credentialRef() == null || p.credentialRef().isBlank())) {
            throw new IllegalArgumentException("Name the secret (credentialRef \"secrets.MY_KEY\") to save a pasted value");
        }
        boolean credentialRequired = RerankerFields.forProvider(provider).stream()
                .anyMatch(f -> "credential".equals(f.type()) && f.required());
        boolean hasCredential = (p.credentialRef() != null && !p.credentialRef().isBlank())
                || (p.secretValue() != null && !p.secretValue().isBlank());
        if (credentialRequired && !hasCredential) {
            throw new IllegalArgumentException("credentialRef is required for " + ScoringModelFactoryImpl.label(provider));
        }
        String model = p.model() == null || p.model().isBlank()
                ? scoringModelFactory.defaultModel(provider) : p.model().trim();
        int candidates = p.candidates() == null ? RetrievalSettings.DEFAULT_RERANK_CANDIDATES : p.candidates();
        int keepTop = p.keepTop() == null ? RetrievalSettings.DEFAULT_RERANK_KEEP_TOP : p.keepTop();
        if (candidates < 1 || candidates > 200) {
            throw new IllegalArgumentException("candidates must be between 1 and 200");
        }
        if (keepTop < 1 || keepTop > candidates) {
            throw new IllegalArgumentException("keepTop must be between 1 and candidates");
        }
        if (p.minScore() != null && (p.minScore() < 0 || p.minScore() > 1)) {
            throw new IllegalArgumentException("minScore must be between 0 and 1");
        }
        Map<String, Object> config = new LinkedHashMap<>();
        Map<String, Object> input = new LinkedHashMap<>();
        if (p.extra() != null) {
            input.putAll(p.extra());
        }
        if (p.config() != null) {
            input.putAll(p.config());
        }
        List<VectorDatabaseFields.Field> fields = RerankerFields.configFields(provider);
        for (String key : input.keySet()) {
            if (fields.stream().noneMatch(f -> f.key().equals(key))) {
                throw new IllegalArgumentException("Unknown config field '" + key + "'");
            }
        }
        for (var field : fields) {
            Object value = input.get(field.key());
            if (value == null || String.valueOf(value).isBlank()) {
                value = field.defaultValue();
            }
            if (value == null) {
                if (field.required()) {
                    throw new IllegalArgumentException(field.label() + " is required");
                }
                continue;
            }
            if ("url".equals(field.type())) {
                try {
                    EmbeddingStoreFactoryImpl.parseUrl(String.valueOf(value).trim(), -1);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(field.label() + ": " + e.getMessage());
                }
                // Admin-configured: private hosts allowed (Qdrant in Docker), cloud metadata never.
                OutboundUrlPolicy.rejectCloudMetadataTarget(String.valueOf(value).trim(), field.label());
            }
            config.put(field.key(), String.valueOf(value).trim());
        }
        return new Validated(provider, model, candidates, keepTop, p.minScore(), config);
    }

    private String payloadHash(RerankerPayload p, Validated v) {
        Map<String, Object> hashed = new LinkedHashMap<>();
        hashed.put("provider", v.provider().name());
        hashed.put("credentialRef", p.credentialRef());
        hashed.put("secretValue", p.secretValue());
        hashed.put("secretEnvironmentIds", p.secretEnvironmentIds() == null ? List.of() : p.secretEnvironmentIds().stream().sorted().toList());
        hashed.put("model", v.model());
        hashed.put("candidates", v.candidates());
        hashed.put("keepTop", v.keepTop());
        hashed.put("minScore", v.minScore());
        hashed.put("config", v.config());
        return testRuns.hash(hashed, List.of());
    }

    // ------------------------------------------------------------------ draft test

    /**
     * Searches {@code knowledgeBaseId} for {@code question} ({@code candidates} results, the KB's own
     * vector store and embedding model), reranks them, and compares. Without a KB, two fixed passages
     * are ranked instead (so a reranker can be verified before any KB is indexed). The credential is
     * resolved in the KB's environment (else the project's default environment).
     */
    public TestResponse test(UUID projectId, RerankerPayload p) {
        support.requireProject(projectId);
        Validated v = validate(p);
        String hash = payloadHash(p, v);
        String question = p.question() == null || p.question().isBlank() ? "How do I reset my password?" : p.question().trim();

        KnowledgeBaseEntity kb = null;
        UUID environmentId;
        if (p.knowledgeBaseId() != null) {
            kb = knowledgeBaseRepository.findById(p.knowledgeBaseId())
                    .filter(k -> projectOfEnvironment(k.getEnvironmentId()).map(projectId::equals).orElse(false))
                    .orElseThrow(() -> new IllegalArgumentException("knowledgeBaseId is not a knowledge base of this project"));
            environmentId = kb.getEnvironmentId();
        } else {
            environmentId = credentials.environments(projectId).stream().findFirst().map(EnvironmentEntity::getId)
                    .orElseThrow(() -> new IllegalArgumentException("The project has no environment"));
        }
        CredentialRefResolver.Resolution credential = ConnectionSupport.pastedAppliesTo(environmentId, p.secretValue(), p.secretEnvironmentIds())
                ? credentials.resolve(p.credentialRef(), p.secretValue(), environmentId)
                : credentials.resolve(p.credentialRef(), environmentId);
        KbInfo kbInfo = kb == null ? null : new KbInfo(kb.getId(), kb.getSlug(), kbSourceRepository.findByKnowledgeBaseId(kb.getId()).size());
        if (!credential.ok()) {
            String env = environmentRepository.findById(environmentId).map(EnvironmentEntity::getName).orElse("this environment");
            return failed(projectId, hash, kbInfo, credential.problem() + " in " + env, null);
        }

        List<Content> candidates;
        try {
            candidates = kb == null ? fixedCandidates() : knowledgeBaseTestQueryService.vectorCandidates(kb, question, v.candidates());
        } catch (RuntimeException e) {
            return failed(projectId, hash, kbInfo, "Knowledge base search failed: " + e.getMessage(), credential.keyHint());
        }
        if (candidates.isEmpty()) {
            return failed(projectId, hash, kbInfo, "The knowledge base returned no passages — index it first, or try another question",
                    credential.keyHint());
        }

        RerankerSpec spec = new RerankerSpec(null, null, v.provider(), v.model(), v.config(), credential.value());
        List<Double> scores;
        long start = System.nanoTime();
        try {
            ScoringModel model = scoringModelFactory.createForTest(spec);
            List<TextSegment> segments = candidates.stream().map(Content::textSegment).toList();
            scores = CompletableFuture.supplyAsync(() -> model.scoreAll(segments, question).content())
                    .get(ConnectionTests.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return failed(projectId, hash, kbInfo, "Timed out after 10s — " + ScoringModelFactoryImpl.label(v.provider()) + " did not respond",
                    credential.keyHint());
        } catch (Exception e) {
            Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
            return failed(projectId, hash, kbInfo, ConnectionTests.describe(ScoringModelFactoryImpl.label(v.provider()), cause),
                    credential.keyHint());
        }
        long latencyMs = (System.nanoTime() - start) / 1_000_000;
        return compare(projectId, hash, kbInfo, candidates, scores, v, latencyMs, credential.keyHint());
    }

    /** Credentials step result, same shape and wording as the language-model {@code verify-credentials}. */
    public record VerifyResult(boolean ok, String keyHint, String message, Long latencyMs) {
    }

    /**
     * Credentials step of the reranker wizard: resolves the credential (a pasted {@code secretValue}
     * wins; otherwise {@code credentialRef} in the project's default environment) and scores one tiny
     * query/passage pair, so a wrong key, URL or model fails here instead of at the Test step. Never
     * records a test run (saving still needs the full draft test).
     */
    public VerifyResult verify(UUID projectId, RerankerPayload p) {
        support.requireProject(projectId);
        Validated v;
        try {
            v = validate(p);
        } catch (IllegalArgumentException e) {
            return new VerifyResult(false, null, e.getMessage(), null);
        }
        // The project's default environment (as documented above), not whichever row comes first.
        List<EnvironmentEntity> projectEnvs = credentials.environments(projectId);
        UUID environmentId = projectEnvs.stream().filter(EnvironmentEntity::isDefault).findFirst()
                .or(() -> projectEnvs.stream().findFirst()).map(EnvironmentEntity::getId)
                .orElseThrow(() -> new IllegalArgumentException("The project has no environment"));
        CredentialRefResolver.Resolution credential = p.secretValue() != null && !p.secretValue().isBlank()
                ? credentials.resolve(p.credentialRef(), p.secretValue(), environmentId)
                : credentials.resolve(p.credentialRef(), environmentId);
        if (!credential.ok()) {
            String env = environmentRepository.findById(environmentId).map(EnvironmentEntity::getName).orElse("this environment");
            return new VerifyResult(false, null, credential.problem() + " in " + env, null);
        }
        RerankerSpec spec = new RerankerSpec(null, null, v.provider(), v.model(), v.config(), credential.value());
        long start = System.nanoTime();
        try {
            ScoringModel model = scoringModelFactory.createForTest(spec);
            CompletableFuture.supplyAsync(() -> model.score(TextSegment.from("Refunds are issued within 5 business days."),
                            "How long do refunds take?").content())
                    .get(ConnectionTests.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return new VerifyResult(false, null, "Timed out after 10s — " + ScoringModelFactoryImpl.label(v.provider()) + " did not respond", null);
        } catch (Exception e) {
            Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
            return new VerifyResult(false, null, ConnectionTests.describe(ScoringModelFactoryImpl.label(v.provider()), cause),
                    (System.nanoTime() - start) / 1_000_000);
        }
        long latencyMs = (System.nanoTime() - start) / 1_000_000;
        boolean hasKey = credential.value() != null && !credential.value().isBlank();
        return new VerifyResult(true, credential.keyHint(), hasKey ? "Key verified" : "Endpoint reachable", latencyMs);
    }

    private TestResponse compare(UUID projectId, String hash, KbInfo kbInfo, List<Content> candidates, List<Double> scores,
                                 Validated v, long latencyMs, String keyHint) {
        List<Passage> before = new ArrayList<>();
        for (int i = 0; i < Math.min(5, candidates.size()); i++) {
            before.add(passage(candidates.get(i), i + 1, vectorScore(candidates.get(i)), null));
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.comparing((Integer i) -> scores.get(i)).reversed());
        List<Integer> kept = order.stream()
                .filter(i -> v.minScore() == null || scores.get(i) >= v.minScore())
                .limit(v.keepTop())
                .toList();
        List<Passage> after = new ArrayList<>();
        for (int r = 0; r < kept.size(); r++) {
            int original = kept.get(r);
            after.add(passage(candidates.get(original), r + 1, scores.get(original), (original + 1) - (r + 1)));
        }
        List<Dropped> dropped = new ArrayList<>();
        for (int i = 0; i < Math.min(5, candidates.size()); i++) {
            if (!kept.contains(i)) {
                Passage p = passage(candidates.get(i), i + 1, scores.get(i), null);
                String reason = v.minScore() != null && scores.get(i) < v.minScore()
                        ? "below " + String.format(Locale.ROOT, "%.2f", v.minScore())
                        : "not in top " + v.keepTop();
                dropped.add(new Dropped(p.title(), p.source(), scores.get(i), reason));
            }
        }
        String summary = summary(kept, v);
        String testRunId = testRuns.record(projectId, ConnectionType.RERANKER, hash, true, Set.of());
        return new TestResponse(testRunId, true, candidates.size(), latencyMs, kbInfo, before, after.stream().limit(5).toList(),
                dropped, summary, null, keyHint);
    }

    private static String summary(List<Integer> kept, Validated v) {
        StringBuilder s = new StringBuilder();
        if (kept.isEmpty()) {
            return "No passage passed the " + String.format(Locale.ROOT, "%.2f", v.minScore()) + " cutoff, so the agent reads nothing from this knowledge base.";
        }
        int from = kept.get(0) + 1;
        s.append(from == 1 ? "The top passage stayed 1st." : "The answer moved from " + ordinal(from) + " to 1st.");
        if (v.minScore() != null && kept.size() < v.keepTop()) {
            s.append(" Only ").append(kept.size()).append(kept.size() == 1 ? " passage" : " passages").append(" passed the ")
                    .append(String.format(Locale.ROOT, "%.2f", v.minScore())).append(" cutoff, so the agent reads ").append(kept.size()).append('.');
        } else {
            s.append(" The agent reads the top ").append(kept.size()).append('.');
        }
        return s.toString();
    }

    private static String ordinal(int n) {
        String suffix = (n % 100 >= 11 && n % 100 <= 13) ? "th" : switch (n % 10) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
        return n + suffix;
    }

    private TestResponse failed(UUID projectId, String hash, KbInfo kbInfo, String message, String keyHint) {
        String testRunId = testRuns.record(projectId, ConnectionType.RERANKER, hash, false, Set.of());
        return new TestResponse(testRunId, false, 0, 0, kbInfo, List.of(), List.of(), List.of(), null, message, keyHint);
    }

    private static List<Content> fixedCandidates() {
        return List.of(
                Content.from(TextSegment.from("Our office is closed on public holidays and reopens the next business day.",
                        new Metadata().put("sourceUri", "sample/office-hours.md"))),
                Content.from(TextSegment.from("To reset your password, open Settings → Security, click \"Reset password\" and follow the link we email you.",
                        new Metadata().put("sourceUri", "sample/account.md"))));
    }

    private static Passage passage(Content content, int rank, double score, Integer movedBy) {
        TextSegment segment = content.textSegment();
        String text = segment.text().strip();
        String firstLine = text.lines().findFirst().orElse("").replaceAll("^#+\\s*", "");
        String title = firstLine.length() > 80 ? firstLine.substring(0, 77) + "…" : firstLine;
        String source = segment.metadata() == null ? null : segment.metadata().getString("sourceUri");
        Object id = content.metadata() == null ? null : content.metadata().get(ContentMetadata.EMBEDDING_ID);
        return new Passage(rank, title, source, Math.round(score * 1000) / 1000.0, id == null ? null : String.valueOf(id), movedBy);
    }

    private static double vectorScore(Content content) {
        Object s = content.metadata() == null ? null : content.metadata().get(ContentMetadata.SCORE);
        return s instanceof Number n ? n.doubleValue() : 0.0;
    }

    // ------------------------------------------------------------------ CRUD

    @Transactional
    public RerankerView create(UUID projectId, RerankerPayload p, String actor) {
        support.requireProject(projectId);
        Validated v = validate(p);
        if (p.name() == null || p.name().isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        testRuns.requirePassing(projectId, ConnectionType.RERANKER, p.testRunId(), payloadHash(p, v));
        support.storePastedSecret(projectId, p.credentialRef(), p.secretValue(), p.secretEnvironmentIds(), actor);
        Instant now = Instant.now();
        RerankerConnectionEntity entity = new RerankerConnectionEntity();
        entity.setProjectId(projectId);
        entity.setSlug(ConnectionSupport.uniqueSlug(p.name(), s -> repository.findByProjectIdAndSlug(projectId, s).isPresent()));
        entity.setCreatedAt(now);
        apply(entity, p, v, now);
        RerankerConnectionEntity saved = repository.save(entity);
        support.audit(actor, "reranker.created", "reranker", saved.getId(), null, auditJson(saved), projectId);
        return toView(saved, attach(saved, p.attachKnowledgeBaseIds(), actor));
    }

    @Transactional
    public RerankerView update(UUID id, RerankerPayload p, String actor) {
        RerankerConnectionEntity entity = require(id);
        Validated v = validate(p);
        if (!v.provider().name().equals(entity.getProvider())) {
            throw new IllegalArgumentException("provider can't change — create a new connection instead");
        }
        testRuns.requirePassing(entity.getProjectId(), ConnectionType.RERANKER, p.testRunId(), payloadHash(p, v));
        support.storePastedSecret(entity.getProjectId(), p.credentialRef(), p.secretValue(), p.secretEnvironmentIds(), actor);
        JsonNode before = auditJson(entity);
        apply(entity, p, v, Instant.now());
        RerankerConnectionEntity saved = repository.save(entity);
        support.audit(actor, "reranker.updated", "reranker", saved.getId(), before, auditJson(saved), saved.getProjectId());
        return toView(saved, attach(saved, p.attachKnowledgeBaseIds(), actor));
    }

    private void apply(RerankerConnectionEntity entity, RerankerPayload p, Validated v, Instant now) {
        entity.setProvider(v.provider().name());
        if (p.name() != null && !p.name().isBlank()) {
            entity.setName(p.name().trim());
        }
        entity.setCredentialRef(p.credentialRef() == null || p.credentialRef().isBlank() ? null : p.credentialRef().trim());
        entity.setModel(v.model());
        entity.setCandidates(v.candidates());
        entity.setKeepTop(v.keepTop());
        entity.setMinScore(v.minScore());
        entity.setConfig(objectMapper.valueToTree(v.config()));
        ObjectNode lastTest = objectMapper.createObjectNode();
        lastTest.put("status", "PASSED");
        lastTest.put("at", now.toString());
        entity.setLastTest(lastTest);
        entity.setUpdatedAt(now);
    }

    /** Attach step: set each KB's {@code retrieval.rerankerId} (git-backed KB change, other retrieval keys kept). */
    private List<String> attach(RerankerConnectionEntity reranker, List<UUID> kbIds, String actor) {
        List<String> warnings = new ArrayList<>();
        if (kbIds == null) {
            return warnings;
        }
        for (UUID kbId : kbIds) {
            KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(kbId)
                    .filter(k -> projectOfEnvironment(k.getEnvironmentId()).map(reranker.getProjectId()::equals).orElse(false))
                    .orElseThrow(() -> new IllegalArgumentException("Knowledge base " + kbId + " is not in this project"));
            try {
                ObjectNode retrieval = kb.getRetrievalConfig() != null && kb.getRetrievalConfig().isObject()
                        ? ((ObjectNode) kb.getRetrievalConfig()).deepCopy() : objectMapper.createObjectNode();
                retrieval.put("rerankerId", reranker.getId().toString());
                Map<String, Object> chunking = kb.getChunkingConfig() == null ? null
                        : objectMapper.convertValue(kb.getChunkingConfig(), new TypeReference<Map<String, Object>>() { });
                gitChangeProposalService.proposeKnowledgeBaseChange(kb.getEnvironmentId(), kb.getId(),
                        new GitChangeProposalService.KnowledgeBaseChangeInput(
                                kb.getEmbeddingModelConfigId() == null ? null : kb.getEmbeddingModelConfigId().toString(), chunking,
                                new GitChangeProposalService.IntegrationChange(false, null, true, retrieval)),
                        kb.getSourceBlobSha(), actor);
            } catch (RuntimeException e) {
                warnings.add("Couldn't attach to knowledge base '" + kb.getSlug() + "': " + e.getMessage());
            }
        }
        return warnings;
    }

    public List<RerankerView> list(UUID projectId) {
        support.requireProject(projectId);
        return repository.findByProjectIdOrderByCreatedAtAsc(projectId).stream().map(e -> toView(e, null)).toList();
    }

    public Optional<RerankerView> get(UUID id) {
        return repository.findById(id).map(e -> toView(e, null));
    }

    @Transactional
    public void delete(UUID id, String actor) {
        RerankerConnectionEntity entity = require(id);
        List<UsageRef> usedBy = usages(entity);
        if (!usedBy.isEmpty()) {
            throw new ConflictException("IN_USE", "'" + entity.getName() + "' is still used by " + usedBy.size()
                    + (usedBy.size() == 1 ? " item" : " items") + " — detach it first", usedBy);
        }
        JsonNode before = auditJson(entity);
        repository.delete(entity);
        support.audit(actor, "reranker.deleted", "reranker", id, before, null, entity.getProjectId());
    }

    public Optional<UUID> projectOf(UUID id) {
        return repository.findById(id).map(RerankerConnectionEntity::getProjectId);
    }

    public List<VectorDatabaseFields.Field> fields(String provider) {
        try {
            return RerankerFields.forProvider(RerankerProvider.valueOf(provider.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            throw new NoSuchElementException("Unknown reranker provider: " + provider);
        }
    }

    public List<RerankerModels.ModelCard> models(String provider) {
        try {
            return RerankerModels.forProvider(RerankerProvider.valueOf(provider.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            throw new NoSuchElementException("Unknown reranker provider: " + provider);
        }
    }

    // ------------------------------------------------------------------ runtime

    /** Runtime spec with the credential resolved in {@code environmentId}; clean error when missing there. */
    public RerankerSpec spec(UUID rerankerId, UUID environmentId) {
        RerankerConnectionEntity entity = require(rerankerId);
        CredentialRefResolver.Resolution credential = credentials.resolve(entity.getCredentialRef(), environmentId);
        if (!credential.ok()) {
            throw new IllegalStateException("Reranker '" + entity.getName() + "': " + credential.problem());
        }
        return new RerankerSpec(entity.getId(), entity.getUpdatedAt(), RerankerProvider.valueOf(entity.getProvider()), entity.getModel(),
                configMap(entity), credential.value());
    }

    public RetrievalSettingsResolver.RerankerDefaults defaults(UUID rerankerId) {
        return repository.findById(rerankerId)
                .map(e -> new RetrievalSettingsResolver.RerankerDefaults(e.getCandidates(), e.getKeepTop(), e.getMinScore()))
                .orElse(null);
    }

    public Optional<UUID> idForSlug(UUID projectId, String slug) {
        return slug == null || slug.isBlank() ? Optional.empty()
                : repository.findByProjectIdAndSlug(projectId, slug).map(RerankerConnectionEntity::getId);
    }

    // ------------------------------------------------------------------ summaries

    @Override
    public ConnectionType type() {
        return ConnectionType.RERANKER;
    }

    @Override
    public List<ConnectionSummary> summaries(UUID projectId) {
        return repository.findByProjectIdOrderByCreatedAtAsc(projectId).stream().map(e -> {
            RerankerView view = toView(e, null);
            String subtitle = (e.getModel() == null ? "custom" : e.getModel()) + " · top " + e.getKeepTop();
            return new ConnectionSummary(e.getId(), ConnectionType.RERANKER, e.getProvider(), e.getName(), subtitle,
                    view.environments(), view.lastTest(), ConnectionSummary.actionFor(view.environments(), view.lastTest()));
        }).toList();
    }

    // ------------------------------------------------------------------ mapping

    private RerankerView toView(RerankerConnectionEntity entity, List<String> warnings) {
        List<EnvironmentAvailability> envs = new ArrayList<>();
        for (EnvironmentEntity env : credentials.environments(entity.getProjectId())) {
            CredentialRefResolver.Resolution r = credentials.resolve(entity.getCredentialRef(), env.getId());
            envs.add(new EnvironmentAvailability(env.getId(), env.getName(), true, r.status(),
                    r.status() == CredentialStatus.OK ? null : r.problem()));
        }
        ConnectionSummary.LastTest lastTest = entity.getLastTest() == null ? null : new ConnectionSummary.LastTest(
                entity.getLastTest().path("status").asText("PASSED"),
                Instant.parse(entity.getLastTest().path("at").asText(entity.getUpdatedAt().toString())), null);
        return new RerankerView(entity.getId(), entity.getProjectId(), entity.getProvider(), entity.getName(), entity.getSlug(),
                entity.getCredentialRef(), entity.getModel(), entity.getCandidates(), entity.getKeepTop(), entity.getMinScore(),
                configMap(entity), envs, usages(entity), lastTest, entity.getCreatedAt(), entity.getUpdatedAt(),
                warnings == null || warnings.isEmpty() ? null : warnings);
    }

    private List<UsageRef> usages(RerankerConnectionEntity entity) {
        String id = entity.getId().toString();
        List<UUID> envIds = environmentRepository.findByProjectId(entity.getProjectId()).stream().map(EnvironmentEntity::getId).toList();
        if (envIds.isEmpty()) {
            return List.of();
        }
        List<UsageRef> refs = new ArrayList<>();
        for (KnowledgeBaseEntity kb : knowledgeBaseRepository.findByEnvironmentIdIn(envIds)) {
            if (id.equals(text(kb.getRetrievalConfig(), "rerankerId"))) {
                refs.add(new UsageRef("KB", kb.getId(), kb.getEnvironmentId(), kb.getSlug(), null, null));
            }
            for (AgentKnowledgeBaseLinkEntity link : linkRepository.findById_KnowledgeBaseId(kb.getId())) {
                if (id.equals(text(link.getRetrievalOverride(), "rerankerId"))) {
                    UUID agentId = link.getId().getAgentId();
                    refs.add(new UsageRef("AGENT_KB_GRANT", kb.getId(), kb.getEnvironmentId(), kb.getSlug(), agentId,
                            agentRepository.findById(agentId).map(AgentEntity::getSlug).orElse(null)));
                }
            }
        }
        return refs;
    }

    private static String text(JsonNode node, String field) {
        return node != null && node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private Map<String, Object> configMap(RerankerConnectionEntity entity) {
        return entity.getConfig() == null ? Map.of()
                : objectMapper.convertValue(entity.getConfig(), new TypeReference<LinkedHashMap<String, Object>>() { });
    }

    private JsonNode auditJson(RerankerConnectionEntity e) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("provider", e.getProvider());
        node.put("name", e.getName());
        node.put("credentialRef", e.getCredentialRef());
        node.put("model", e.getModel());
        node.put("candidates", e.getCandidates());
        node.put("keepTop", e.getKeepTop());
        if (e.getMinScore() != null) {
            node.put("minScore", e.getMinScore());
        }
        node.set("config", e.getConfig());
        return node;
    }

    private RerankerConnectionEntity require(UUID id) {
        return repository.findById(id).orElseThrow(() -> new NoSuchElementException("Reranker not found: " + id));
    }

    private Optional<UUID> projectOfEnvironment(UUID environmentId) {
        return environmentRepository.findById(environmentId).map(EnvironmentEntity::getProjectId);
    }
}
