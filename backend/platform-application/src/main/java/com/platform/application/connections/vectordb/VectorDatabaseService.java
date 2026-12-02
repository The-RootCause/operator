package com.platform.application.connections.vectordb;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.domain.integration.MetadataField;
import com.platform.domain.integration.Similarity;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import com.platform.langchain4j.integration.EmbeddingStoreFactory;
import com.platform.langchain4j.integration.EmbeddingStoreFactoryImpl;
import com.platform.langchain4j.integration.RoundTripResult;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.VectorDatabaseConnectionEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Vector database connections (contract v2 §3): validation, the per-environment
 * round-trip draft test, CRUD (saves need a passing {@code testRunId}), the catalog-page summary,
 * and the runtime resolution a KB uses ({@link #resolveForEnvironment}).
 *
 * <p><b>Shared collections:</b> one connection = one collection per environment (or one shared
 * collection when {@code separatePerEnvironment} is false), used by every KB pointing at it — so
 * every vector written carries a {@code knowledgeBaseId} metadata key and retrieval filters on it.
 * The built-in pgvector store keeps its one-table-per-KB layout.
 */
@Service
public class VectorDatabaseService implements ConnectionSummaryProvider {

    private static final Pattern COLLECTION = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,62}$");
    private static final Pattern FIELD = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Set<String> RESERVED_FIELDS = Set.of("knowledgeBaseId", "sourceId", "sourceUri", "text_segment", "platformSample");
    private static final Set<String> FIELD_TYPES = Set.of("TEXT", "KEYWORD", "DATE", "NUMBER", "BOOLEAN");

    // ------------------------------------------------------------------ views

    public record EnvironmentView(UUID environmentId, String envName, boolean enabled, CredentialStatus credentialStatus,
                                  String problem, String collectionName, String lastTestStatus) {
    }

    public record UsageRef(String type, UUID knowledgeBaseId, UUID environmentId, String slug) {
    }

    public record VectorDatabaseView(UUID id, UUID projectId, String provider, String name, String slug, boolean builtIn,
                                     Map<String, Object> connection, String credentialRef, VectorDatabasePayload.Index index,
                                     List<EnvironmentView> environments, List<UsageRef> usedBy, ConnectionSummary.LastTest lastTest,
                                     Instant createdAt, Instant updatedAt, List<String> warnings) {
    }

    public record Cell(String status, long latencyMs, String code) {
    }

    public record StepRow(String key, String label, Map<String, Cell> results) {
    }

    public record Problem(UUID environmentId, String envName, String title, String detail) {
    }

    public record SampleSearch(String environmentName, String query, List<RoundTripResult.SampleHit> results) {
    }

    public record EnvironmentColumn(UUID environmentId, String envName, String collectionName) {
    }

    public record TestResponse(String testRunId, boolean passed, int failedChecks, List<EnvironmentColumn> environments,
                               List<StepRow> steps, List<Problem> problems, SampleSearch sampleSearch) {
    }

    /** What a KB in one environment needs at runtime. */
    public record ResolvedStore(VectorDatabaseSpec spec, String collection, int dimensions, UUID embeddingModelConfigId) {
    }

    private record Validated(VectorDatabaseProvider provider, Map<String, Object> connection, VectorDatabasePayload.Index index,
                             Similarity similarity) {
    }

    private final VectorDatabaseConnectionRepository repository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KbSourceRepository kbSourceRepository;
    private final KbDocumentRepository kbDocumentRepository;
    private final EnvironmentRepository environmentRepository;
    private final CredentialRefResolver credentials;
    private final TestRunRegistry testRuns;
    private final ConnectionsCatalog catalog;
    private final ConnectionSupport support;
    private final EmbeddingStoreFactory embeddingStoreFactory;
    private final GitChangeProposalService gitChangeProposalService;
    private final ObjectMapper objectMapper;
    /** payload hash → latest per-environment outcome, so "Retry staging" completes an earlier run. */
    private final Map<String, Map<UUID, Boolean>> outcomesByHash = new ConcurrentHashMap<>();

    public VectorDatabaseService(VectorDatabaseConnectionRepository repository, KnowledgeBaseRepository knowledgeBaseRepository,
                                 KbSourceRepository kbSourceRepository, KbDocumentRepository kbDocumentRepository,
                                 EnvironmentRepository environmentRepository, CredentialRefResolver credentials,
                                 TestRunRegistry testRuns, ConnectionsCatalog catalog, ConnectionSupport support,
                                 EmbeddingStoreFactory embeddingStoreFactory,
                                 @Lazy GitChangeProposalService gitChangeProposalService, ObjectMapper objectMapper) {
        this.repository = repository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.kbSourceRepository = kbSourceRepository;
        this.kbDocumentRepository = kbDocumentRepository;
        this.environmentRepository = environmentRepository;
        this.credentials = credentials;
        this.testRuns = testRuns;
        this.catalog = catalog;
        this.support = support;
        this.embeddingStoreFactory = embeddingStoreFactory;
        this.gitChangeProposalService = gitChangeProposalService;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ validation

    private Validated validate(VectorDatabasePayload p) {
        if (p == null || p.provider() == null) {
            throw new IllegalArgumentException("provider is required");
        }
        String providerName = p.provider().trim().toUpperCase(Locale.ROOT);
        catalog.requireAvailable(ConnectionType.VECTOR_DATABASE, providerName);
        VectorDatabaseProvider provider = VectorDatabaseProvider.valueOf(providerName);
        Map<String, Object> connection = new LinkedHashMap<>();
        Map<String, Object> input = p.connection() == null ? Map.of() : p.connection();
        for (VectorDatabaseFields.Field field : VectorDatabaseFields.connectionFields(provider)) {
            Object value = input.get(field.key());
            if (value == null || String.valueOf(value).isBlank()) {
                value = field.defaultValue();
            }
            if (value == null && field.required()) {
                throw new IllegalArgumentException(field.label() + " is required");
            }
            if (value != null && "url".equals(field.type())) {
                try {
                    EmbeddingStoreFactoryImpl.parseUrl(String.valueOf(value).trim(), -1);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(field.label() + ": " + e.getMessage());
                }
                // Admin-configured: private hosts allowed (Qdrant in Docker), cloud metadata never.
                OutboundUrlPolicy.rejectCloudMetadataTarget(String.valueOf(value).trim(), field.label());
            }
            if (value != null) {
                connection.put(field.key(), value instanceof String s ? s.trim() : value);
            }
        }
        for (String key : input.keySet()) {
            if (VectorDatabaseFields.connectionFields(provider).stream().noneMatch(f -> f.key().equals(key))) {
                throw new IllegalArgumentException("Unknown connection field '" + key + "'");
            }
        }
        if (provider == VectorDatabaseProvider.PGVECTOR && !String.valueOf(connection.get("jdbcUrl")).startsWith("jdbc:postgresql://")) {
            throw new IllegalArgumentException("JDBC URL must start with jdbc:postgresql://");
        }
        if (provider == VectorDatabaseProvider.PGVECTOR) {
            OutboundUrlPolicy.rejectCloudMetadataTarget(
                    String.valueOf(connection.get("jdbcUrl")).substring("jdbc:".length()), "JDBC URL");
        }
        CredentialRefResolver.validate(p.credentialRef());
        boolean hasCredential = (p.credentialRef() != null && !p.credentialRef().isBlank())
                || (p.secretValue() != null && !p.secretValue().isBlank());
        if (VectorDatabaseFields.credentialRequired(provider) && !hasCredential) {
            throw new IllegalArgumentException(EmbeddingStoreFactoryImpl.label(provider) + " needs a credential (credentialRef)");
        }
        if (p.secretValue() != null && !p.secretValue().isBlank() && (p.credentialRef() == null || p.credentialRef().isBlank())) {
            throw new IllegalArgumentException("Name the secret (credentialRef \"secrets.MY_KEY\") to save a pasted value");
        }

        VectorDatabasePayload.Index index = p.index();
        if (index == null) {
            throw new IllegalArgumentException("index is required");
        }
        String mode = index.mode() == null ? "CREATE" : index.mode().trim().toUpperCase(Locale.ROOT);
        if (!mode.equals("CREATE") && !mode.equals("EXISTING")) {
            throw new IllegalArgumentException("index.mode must be CREATE or EXISTING");
        }
        if (index.collectionName() == null || !COLLECTION.matcher(index.collectionName().trim()).matches()) {
            throw new IllegalArgumentException("index.collectionName must be 1-63 letters, digits, '-' or '_'");
        }
        if (index.dimensions() == null || index.dimensions() < 2 || index.dimensions() > 65536) {
            throw new IllegalArgumentException("index.dimensions is required (2-65536) — it's set by the embedding model");
        }
        Similarity similarity;
        try {
            similarity = index.similarity() == null ? Similarity.COSINE : Similarity.valueOf(index.similarity().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("index.similarity must be COSINE, DOT_PRODUCT or EUCLIDEAN");
        }
        if (!embeddingStoreFactory.similarities(provider).contains(similarity)) {
            throw new IllegalArgumentException(EmbeddingStoreFactoryImpl.label(provider) + " supports "
                    + embeddingStoreFactory.similarities(provider).stream().map(Enum::name).sorted().toList() + " similarity only");
        }
        List<MetadataField> fields = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (MetadataField f : index.metadataFields() == null ? List.<MetadataField>of() : index.metadataFields()) {
            if (f == null || f.name() == null || !FIELD.matcher(f.name()).matches()) {
                throw new IllegalArgumentException("Metadata field names must be letters, digits and underscores");
            }
            if (RESERVED_FIELDS.contains(f.name()) || !seen.add(f.name())) {
                throw new IllegalArgumentException("Metadata field '" + f.name() + "' is reserved or duplicated");
            }
            String type = f.type() == null ? "KEYWORD" : f.type().trim().toUpperCase(Locale.ROOT);
            if (!FIELD_TYPES.contains(type)) {
                throw new IllegalArgumentException("Metadata field type must be one of " + FIELD_TYPES);
            }
            fields.add(new MetadataField(f.name(), type, f.filterable()));
        }
        VectorDatabasePayload.Index normalized = new VectorDatabasePayload.Index(mode, index.collectionName().trim(),
                index.embeddingModelConfigId(), index.dimensions(), similarity.name(),
                index.separatePerEnvironment() == null || index.separatePerEnvironment(), List.copyOf(fields));
        return new Validated(provider, connection, normalized, similarity);
    }

    private String payloadHash(VectorDatabasePayload p, Validated v) {
        Map<String, Object> hashed = new LinkedHashMap<>();
        hashed.put("provider", v.provider().name());
        hashed.put("connection", v.connection());
        hashed.put("credentialRef", p.credentialRef());
        hashed.put("secretValue", p.secretValue());
        hashed.put("secretEnvironmentIds", p.secretEnvironmentIds() == null ? List.of() : p.secretEnvironmentIds().stream().sorted().toList());
        hashed.put("index", v.index());
        return testRuns.hash(hashed, List.of());
    }

    // ------------------------------------------------------------------ draft test

    public TestResponse test(UUID projectId, VectorDatabasePayload p) {
        support.requireProject(projectId);
        Validated v = validate(p);
        String hash = payloadHash(p, v);
        List<EnvironmentEntity> envs = credentials.environments(projectId);
        Set<UUID> only = p.environmentIds() == null || p.environmentIds().isEmpty() ? null : Set.copyOf(p.environmentIds());
        MetadataField filterField = v.index().metadataFields().stream().filter(MetadataField::filterable).findFirst().orElse(null);
        boolean create = "CREATE".equals(v.index().mode());

        List<EnvironmentColumn> columns = new ArrayList<>();
        Map<UUID, RoundTripResult> results = new LinkedHashMap<>();
        List<Problem> problems = new ArrayList<>();
        Map<UUID, Boolean> outcomes = outcomesByHash.computeIfAbsent(hash, h -> new ConcurrentHashMap<>());
        SampleSearch sample = null;
        for (EnvironmentEntity env : envs) {
            if (only != null && !only.contains(env.getId())) {
                continue;
            }
            String collection = collectionFor(v.provider(), v.index().collectionName(), v.index().separatePerEnvironment(), env.getBranchName());
            columns.add(new EnvironmentColumn(env.getId(), env.getName(), collection));
            CredentialRefResolver.Resolution credential = ConnectionSupport.pastedAppliesTo(env.getId(), p.secretValue(), p.secretEnvironmentIds())
                    ? credentials.resolve(p.credentialRef(), p.secretValue(), env.getId())
                    : credentials.resolve(p.credentialRef(), env.getId());
            RoundTripResult result;
            if (!credential.ok()) {
                result = missingCredential(create, credential);
                String key = CredentialRefResolver.variableKey(p.credentialRef()).orElse(String.valueOf(p.credentialRef()));
                problems.add(new Problem(env.getId(), env.getName(), env.getName() + ": " + credential.problem(),
                        credential.status() == CredentialStatus.MISSING
                                ? "The secret " + key + " isn't set in " + env.getName() + ". Add it under Variables, or paste a value and save it into " + env.getName() + "."
                                : "The variable " + key + " in " + env.getName() + " isn't marked secret. Mark it secret, or use another secret."));
            } else {
                VectorDatabaseSpec spec = new VectorDatabaseSpec(null, null, v.provider(), v.connection(), credential.value(),
                        v.similarity(), v.index().metadataFields());
                result = embeddingStoreFactory.roundTrip(spec, collection, v.index().dimensions(), create, filterField);
                result.firstFailure().ifPresent(f -> problems.add(problemFor(env, v, collection, f)));
                if (sample == null && result.steps().stream().anyMatch(s -> s.key().equals("SEARCH") && s.status() == RoundTripResult.Status.OK)) {
                    sample = new SampleSearch(env.getName(), "How long do refunds take", result.sampleSearch());
                }
            }
            results.put(env.getId(), result);
            outcomes.put(env.getId(), result.passed());
        }

        List<StepRow> rows = new ArrayList<>();
        List<String> keys = List.of("REACH", create ? "CREATE_COLLECTION" : "CHECK_COLLECTION", "WRITE_SAMPLES", "SEARCH", "FILTER", "DELETE_SAMPLES");
        for (int i = 0; i < keys.size(); i++) {
            Map<String, Cell> cells = new LinkedHashMap<>();
            for (Map.Entry<UUID, RoundTripResult> e : results.entrySet()) {
                RoundTripResult.Step step = e.getValue().steps().get(i);
                cells.put(e.getKey().toString(), new Cell(step.status().name(), step.latencyMs(), step.code()));
            }
            rows.add(new StepRow(keys.get(i), stepLabel(keys.get(i), v, filterField), cells));
        }
        int failedChecks = (int) results.values().stream().flatMap(r -> r.steps().stream())
                .filter(s -> s.status() == RoundTripResult.Status.FAILED).count();

        // Overall verdict covers every project environment, combining this run with earlier runs of the
        // same payload (so retrying one environment can complete the picture).
        Set<UUID> failed = new HashSet<>();
        for (EnvironmentEntity env : envs) {
            if (!Boolean.TRUE.equals(outcomes.get(env.getId()))) {
                failed.add(env.getId());
            }
        }
        boolean passed = failed.isEmpty();
        String testRunId = testRuns.record(projectId, ConnectionType.VECTOR_DATABASE, hash, passed, failed);
        return new TestResponse(testRunId, passed, failedChecks, columns, rows, problems, sample);
    }

    private String collectionFor(VectorDatabaseProvider provider, String base, boolean separate, String branch) {
        return embeddingStoreFactory.normalizeCollection(provider, VectorDatabaseNaming.collection(base, separate, branch));
    }

    private static RoundTripResult missingCredential(boolean create, CredentialRefResolver.Resolution credential) {
        List<RoundTripResult.Step> steps = new ArrayList<>();
        String code = credential.status() == CredentialStatus.MISSING ? "no key" : "bad key";
        steps.add(new RoundTripResult.Step("REACH", RoundTripResult.Status.FAILED, 0, code, credential.problem()));
        for (String key : List.of(create ? "CREATE_COLLECTION" : "CHECK_COLLECTION", "WRITE_SAMPLES", "SEARCH", "FILTER", "DELETE_SAMPLES")) {
            steps.add(new RoundTripResult.Step(key, RoundTripResult.Status.SKIPPED, 0, null, null));
        }
        return new RoundTripResult(steps, List.of());
    }

    private static String stepLabel(String key, Validated v, MetadataField filterField) {
        boolean pg = v.provider() == VectorDatabaseProvider.PGVECTOR || v.provider() == VectorDatabaseProvider.MARIADB
                || v.provider() == VectorDatabaseProvider.ORACLE;
        return switch (key) {
            case "REACH" -> pg ? "Reach the database" : "Reach the cluster";
            case "CREATE_COLLECTION" -> pg ? "Create table" : "Create collection";
            case "CHECK_COLLECTION" -> pg ? "Table exists" : "Collection exists";
            case "WRITE_SAMPLES" -> "Write 3 sample passages";
            case "SEARCH" -> "Search returns the right passage first";
            case "FILTER" -> filterField == null ? "Filter by metadata" : "Filter by " + filterField.name() + " = " + sampleValueLabel(filterField);
            case "DELETE_SAMPLES" -> "Delete sample data";
            default -> key;
        };
    }

    private static String sampleValueLabel(MetadataField field) {
        return switch (field.type()) {
            case "NUMBER" -> "3";
            case "BOOLEAN" -> "true";
            case "DATE" -> "\"2026-01-03\"";
            default -> "\"de\"";
        };
    }

    private static Problem problemFor(EnvironmentEntity env, Validated v, String collection, RoundTripResult.Step step) {
        String label = EmbeddingStoreFactoryImpl.label(v.provider());
        String envName = env.getName();
        if (step.key().equals("CREATE_COLLECTION") && "403".equals(step.code())) {
            return new Problem(env.getId(), envName, envName + ": the key can read but not create collections",
                    label + " returned 403 Forbidden. Give the " + envName + " key write access, or create " + collection
                            + " yourself and switch to \"Use existing\".");
        }
        if (step.key().equals("CHECK_COLLECTION") && "missing".equals(step.code())) {
            return new Problem(env.getId(), envName, envName + ": " + collection + " doesn't exist",
                    "Create it yourself, or switch to \"Create new collection\".");
        }
        if (step.key().equals("REACH")) {
            return new Problem(env.getId(), envName, envName + ": can't reach " + label, step.message());
        }
        if ("401".equals(step.code())) {
            return new Problem(env.getId(), envName, envName + ": the key was rejected", label + " returned 401 Unauthorized — check the " + envName + " key.");
        }
        return new Problem(env.getId(), envName, envName + ": " + step.key().toLowerCase(Locale.ROOT).replace('_', ' ') + " failed",
                step.message());
    }

    // ------------------------------------------------------------------ CRUD

    @Transactional
    public VectorDatabaseView create(UUID projectId, VectorDatabasePayload p, String actor) {
        support.requireProject(projectId);
        Validated v = validate(p);
        if (p.name() == null || p.name().isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        List<UUID> skipped = support.resolveEnvironmentRefs(projectId, p.skippedEnvironments());
        String hash = payloadHash(p, v);
        testRuns.requirePassing(projectId, ConnectionType.VECTOR_DATABASE, p.testRunId(), hash, skipped);
        support.storePastedSecret(projectId, p.credentialRef(), p.secretValue(), p.secretEnvironmentIds(), actor);

        Instant now = Instant.now();
        VectorDatabaseConnectionEntity entity = new VectorDatabaseConnectionEntity();
        entity.setProjectId(projectId);
        entity.setSlug(ConnectionSupport.uniqueSlug(p.name(), s -> repository.findByProjectIdAndSlug(projectId, s).isPresent()
                || "builtin".equals(s)));
        entity.setCreatedAt(now);
        apply(entity, p, v, skipped, now);
        VectorDatabaseConnectionEntity saved = repository.save(entity);
        support.audit(actor, "vectorDatabase.created", "vectorDatabase", saved.getId(), null, auditJson(saved), projectId);
        List<String> warnings = useInKnowledge(saved, p.useInKnowledge(), actor);
        return toView(saved, warnings);
    }

    @Transactional
    public VectorDatabaseView update(UUID id, VectorDatabasePayload p, String actor) {
        VectorDatabaseConnectionEntity entity = require(id);
        Validated v = validate(p);
        if (!v.provider().name().equals(entity.getProvider())) {
            throw new IllegalArgumentException("provider can't change — create a new connection instead");
        }
        List<UUID> skipped = support.resolveEnvironmentRefs(entity.getProjectId(), p.skippedEnvironments());
        testRuns.requirePassing(entity.getProjectId(), ConnectionType.VECTOR_DATABASE, p.testRunId(), payloadHash(p, v), skipped);
        support.storePastedSecret(entity.getProjectId(), p.credentialRef(), p.secretValue(), p.secretEnvironmentIds(), actor);
        JsonNode before = auditJson(entity);
        apply(entity, p, v, skipped, Instant.now());
        VectorDatabaseConnectionEntity saved = repository.save(entity);
        support.audit(actor, "vectorDatabase.updated", "vectorDatabase", saved.getId(), before, auditJson(saved), saved.getProjectId());
        List<String> warnings = useInKnowledge(saved, p.useInKnowledge(), actor);
        return toView(saved, warnings);
    }

    private void apply(VectorDatabaseConnectionEntity entity, VectorDatabasePayload p, Validated v, List<UUID> skipped, Instant now) {
        entity.setProvider(v.provider().name());
        if (p.name() != null && !p.name().isBlank()) {
            entity.setName(p.name().trim());
        }
        entity.setConnection(objectMapper.valueToTree(v.connection()));
        entity.setCredentialRef(p.credentialRef() == null || p.credentialRef().isBlank() ? null : p.credentialRef().trim());
        entity.setIndexConfig(objectMapper.valueToTree(v.index()));
        ObjectNode state = objectMapper.createObjectNode();
        for (EnvironmentEntity env : credentials.environments(entity.getProjectId())) {
            state.putObject(env.getId().toString()).put("enabled", !skipped.contains(env.getId()));
        }
        entity.setEnvironmentState(state);
        ObjectNode lastTest = objectMapper.createObjectNode();
        lastTest.put("status", skipped.isEmpty() ? "PASSED" : "FAILED");
        lastTest.put("at", now.toString());
        var failed = lastTest.putArray("failedEnvironmentIds");
        skipped.forEach(s -> failed.add(s.toString()));
        entity.setLastTest(lastTest);
        entity.setUpdatedAt(now);
    }

    /** MOVE: repoint each KB through the normal git-backed KB change (kb.yaml + row), which flags it for reindex. */
    private List<String> useInKnowledge(VectorDatabaseConnectionEntity db, VectorDatabasePayload.UseInKnowledge use, String actor) {
        List<String> warnings = new ArrayList<>();
        if (use == null || use.mode() == null || !"MOVE".equalsIgnoreCase(use.mode()) || use.knowledgeBaseIds() == null) {
            return warnings;
        }
        UUID modelId = index(db).embeddingModelConfigId();
        for (UUID kbId : use.knowledgeBaseIds()) {
            KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(kbId)
                    .filter(k -> projectOfEnvironment(k.getEnvironmentId()).map(db.getProjectId()::equals).orElse(false))
                    .orElseThrow(() -> new IllegalArgumentException("Knowledge base " + kbId + " is not in this project"));
            try {
                String embeddingRef = modelId != null ? modelId.toString()
                        : kb.getEmbeddingModelConfigId() == null ? null : kb.getEmbeddingModelConfigId().toString();
                Map<String, Object> chunking = kb.getChunkingConfig() == null ? null
                        : objectMapper.convertValue(kb.getChunkingConfig(), new TypeReference<Map<String, Object>>() { });
                gitChangeProposalService.proposeKnowledgeBaseChange(kb.getEnvironmentId(), kb.getId(),
                        new GitChangeProposalService.KnowledgeBaseChangeInput(embeddingRef, chunking,
                                new GitChangeProposalService.IntegrationChange(true, db.getId(), false, null)),
                        kb.getSourceBlobSha(), actor);
            } catch (RuntimeException e) {
                warnings.add("Couldn't move knowledge base '" + kb.getSlug() + "': " + e.getMessage());
            }
        }
        return warnings;
    }

    public List<VectorDatabaseView> list(UUID projectId) {
        support.requireProject(projectId);
        return repository.findByProjectIdOrderByCreatedAtAsc(projectId).stream().map(e -> toView(e, null)).toList();
    }

    public Optional<VectorDatabaseView> get(UUID id) {
        return repository.findById(id).map(e -> toView(e, null));
    }

    @Transactional
    public void delete(UUID id, String actor) {
        VectorDatabaseConnectionEntity entity = require(id);
        List<UsageRef> usedBy = usages(entity.getId());
        if (!usedBy.isEmpty()) {
            throw new ConflictException("IN_USE", "'" + entity.getName() + "' is still used by " + usedBy.size()
                    + (usedBy.size() == 1 ? " knowledge base" : " knowledge bases") + " — move them first", usedBy);
        }
        JsonNode before = auditJson(entity);
        repository.delete(entity);
        support.audit(actor, "vectorDatabase.deleted", "vectorDatabase", id, before, null, entity.getProjectId());
    }

    public Optional<UUID> projectOf(UUID id) {
        return repository.findById(id).map(VectorDatabaseConnectionEntity::getProjectId);
    }

    // ------------------------------------------------------------------ runtime

    /** The store a KB in {@code environmentId} uses; throws a clean message when the credential is missing there. */
    public ResolvedStore resolveForEnvironment(UUID vectorDatabaseId, UUID environmentId) {
        VectorDatabaseConnectionEntity entity = require(vectorDatabaseId);
        EnvironmentEntity env = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        CredentialRefResolver.Resolution credential = credentials.resolve(entity.getCredentialRef(), environmentId);
        if (!credential.ok()) {
            throw new IllegalStateException("Vector database '" + entity.getName() + "': " + credential.problem() + " in " + env.getName());
        }
        VectorDatabasePayload.Index index = index(entity);
        VectorDatabaseProvider provider = VectorDatabaseProvider.valueOf(entity.getProvider());
        Similarity similarity = Similarity.valueOf(index.similarity());
        VectorDatabaseSpec spec = new VectorDatabaseSpec(entity.getId(), entity.getUpdatedAt(), provider, connectionMap(entity),
                credential.value(), similarity, index.metadataFields() == null ? List.of() : index.metadataFields());
        String collection = collectionFor(provider, index.collectionName(), Boolean.TRUE.equals(index.separatePerEnvironment()), env.getBranchName());
        return new ResolvedStore(spec, collection, index.dimensions(), index.embeddingModelConfigId());
    }

    public Optional<UUID> idForSlug(UUID projectId, String slug) {
        if (slug == null || slug.isBlank() || "builtin".equals(slug)) {
            return Optional.empty();
        }
        return repository.findByProjectIdAndSlug(projectId, slug).map(VectorDatabaseConnectionEntity::getId);
    }

    // ------------------------------------------------------------------ catalog fields

    public boolean supportsMetadataFilter(VectorDatabaseProvider provider) {
        return embeddingStoreFactory.supportsMetadataFilter(provider);
    }

    public List<VectorDatabaseFields.Field> fields(String provider) {
        return VectorDatabaseFields.forProvider(providerOf(provider));
    }

    /**
     * The exact per-environment collection names the test, save and runtime use for {@code base}:
     * {@link VectorDatabaseNaming} plus the provider's own normalization, so the wizard's
     * preview never shows a name the store won't actually get (Pinecone: {@code x__main} → {@code x-main}).
     */
    public List<EnvironmentColumn> collectionNames(UUID projectId, String provider, String base, boolean separatePerEnvironment) {
        VectorDatabaseProvider p = providerOf(provider);
        if (base == null || base.isBlank()) {
            return List.of();
        }
        List<EnvironmentColumn> out = new ArrayList<>();
        for (EnvironmentEntity env : credentials.environments(projectId)) {
            out.add(new EnvironmentColumn(env.getId(), env.getName(),
                    collectionFor(p, base.trim(), separatePerEnvironment, env.getBranchName())));
        }
        return out;
    }

    private static VectorDatabaseProvider providerOf(String provider) {
        try {
            return VectorDatabaseProvider.valueOf(provider.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new NoSuchElementException("Unknown vector database provider: " + provider);
        }
    }

    // ------------------------------------------------------------------ summaries (catalog page)

    @Override
    public ConnectionType type() {
        return ConnectionType.VECTOR_DATABASE;
    }

    @Override
    public List<ConnectionSummary> summaries(UUID projectId) {
        List<ConnectionSummary> out = new ArrayList<>();
        for (VectorDatabaseConnectionEntity entity : repository.findByProjectIdOrderByCreatedAtAsc(projectId)) {
            VectorDatabaseView view = toView(entity, null);
            List<EnvironmentAvailability> envs = view.environments().stream()
                    .map(e -> new EnvironmentAvailability(e.environmentId(), e.envName(), e.enabled(), e.credentialStatus(), e.problem()))
                    .toList();
            int docs = documentCount(view.usedBy());
            String subtitle = view.index().collectionName() + " · " + docs + (docs == 1 ? " doc" : " docs");
            out.add(new ConnectionSummary(entity.getId(), ConnectionType.VECTOR_DATABASE, entity.getProvider(), entity.getName(),
                    subtitle, envs, view.lastTest(), ConnectionSummary.actionFor(envs, view.lastTest())));
        }
        builtInSummary(projectId).ifPresent(out::add);
        return out;
    }

    /** The built-in store is listed only once a KB actually uses it (indexed, no vector database). */
    private Optional<ConnectionSummary> builtInSummary(UUID projectId) {
        List<EnvironmentEntity> envs = credentials.environments(projectId);
        List<UUID> envIds = envs.stream().map(EnvironmentEntity::getId).toList();
        if (envIds.isEmpty()) {
            return Optional.empty();
        }
        List<KnowledgeBaseEntity> kbs = knowledgeBaseRepository.findByEnvironmentIdIn(envIds).stream()
                .filter(kb -> kb.getVectorDatabaseId() == null && kb.getLastRefreshedAt() != null)
                .toList();
        if (kbs.isEmpty()) {
            return Optional.empty();
        }
        Set<UUID> usedEnvs = new HashSet<>();
        kbs.forEach(kb -> usedEnvs.add(kb.getEnvironmentId()));
        List<EnvironmentAvailability> availability = envs.stream()
                .map(e -> new EnvironmentAvailability(e.getId(), e.getName(), usedEnvs.contains(e.getId()), CredentialStatus.OK, null))
                .toList();
        return Optional.of(new ConnectionSummary(null, ConnectionType.VECTOR_DATABASE, VectorDatabaseProvider.PGVECTOR_BUILTIN.name(),
                "Postgres pgvector (built-in)", kbs.size() + (kbs.size() == 1 ? " knowledge base" : " knowledge bases"),
                availability, null, "MANAGE"));
    }

    // ------------------------------------------------------------------ mapping

    private VectorDatabaseView toView(VectorDatabaseConnectionEntity entity, List<String> warnings) {
        VectorDatabasePayload.Index index = index(entity);
        VectorDatabaseProvider provider = VectorDatabaseProvider.valueOf(entity.getProvider());
        JsonNode state = entity.getEnvironmentState();
        Set<String> failedEnvs = new HashSet<>();
        if (entity.getLastTest() != null && entity.getLastTest().has("failedEnvironmentIds")) {
            entity.getLastTest().get("failedEnvironmentIds").forEach(n -> failedEnvs.add(n.asText()));
        }
        List<EnvironmentView> envs = new ArrayList<>();
        String failedEnvironmentName = null;
        for (EnvironmentEntity env : credentials.environments(entity.getProjectId())) {
            JsonNode s = state == null ? null : state.get(env.getId().toString());
            boolean enabled = s == null || s.path("enabled").asBoolean(true);
            CredentialRefResolver.Resolution credential = credentials.resolve(entity.getCredentialRef(), env.getId());
            boolean testFailed = failedEnvs.contains(env.getId().toString());
            if (testFailed && failedEnvironmentName == null) {
                failedEnvironmentName = env.getName();
            }
            String problem = credential.problem() != null ? credential.problem() : testFailed ? "test failed" : null;
            String collection = collectionFor(provider, index.collectionName(), Boolean.TRUE.equals(index.separatePerEnvironment()), env.getBranchName());
            envs.add(new EnvironmentView(env.getId(), env.getName(), enabled, credential.status(), problem, collection,
                    testFailed ? "FAILED" : entity.getLastTest() == null ? null : "PASSED"));
        }
        ConnectionSummary.LastTest lastTest = entity.getLastTest() == null ? null : new ConnectionSummary.LastTest(
                entity.getLastTest().path("status").asText("PASSED"),
                Instant.parse(entity.getLastTest().path("at").asText(entity.getUpdatedAt().toString())),
                failedEnvironmentName);
        return new VectorDatabaseView(entity.getId(), entity.getProjectId(), entity.getProvider(), entity.getName(), entity.getSlug(),
                false, connectionMap(entity), entity.getCredentialRef(), index, envs, usages(entity.getId()), lastTest,
                entity.getCreatedAt(), entity.getUpdatedAt(), warnings == null || warnings.isEmpty() ? null : warnings);
    }

    private List<UsageRef> usages(UUID id) {
        return knowledgeBaseRepository.findByVectorDatabaseId(id).stream()
                .map(kb -> new UsageRef("KB", kb.getId(), kb.getEnvironmentId(), kb.getSlug())).toList();
    }

    private int documentCount(List<UsageRef> usedBy) {
        int count = 0;
        for (UsageRef ref : usedBy) {
            for (var source : kbSourceRepository.findByKnowledgeBaseId(ref.knowledgeBaseId())) {
                count += kbDocumentRepository.findByKbSourceId(source.getId()).size();
            }
        }
        return count;
    }

    private VectorDatabasePayload.Index index(VectorDatabaseConnectionEntity entity) {
        return objectMapper.convertValue(entity.getIndexConfig(), VectorDatabasePayload.Index.class);
    }

    private Map<String, Object> connectionMap(VectorDatabaseConnectionEntity entity) {
        return entity.getConnection() == null ? Map.of()
                : objectMapper.convertValue(entity.getConnection(), new TypeReference<LinkedHashMap<String, Object>>() { });
    }

    private JsonNode auditJson(VectorDatabaseConnectionEntity entity) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("provider", entity.getProvider());
        node.put("name", entity.getName());
        node.put("credentialRef", entity.getCredentialRef());
        node.set("connection", entity.getConnection());
        node.set("index", entity.getIndexConfig());
        return node;
    }

    private VectorDatabaseConnectionEntity require(UUID id) {
        return repository.findById(id).orElseThrow(() -> new NoSuchElementException("Vector database not found: " + id));
    }

    private Optional<UUID> projectOfEnvironment(UUID environmentId) {
        return environmentRepository.findById(environmentId).map(EnvironmentEntity::getProjectId);
    }

}
