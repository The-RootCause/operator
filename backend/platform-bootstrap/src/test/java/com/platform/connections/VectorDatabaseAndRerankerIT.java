package com.platform.connections;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.knowledge.KnowledgeIngestionService;
import com.platform.application.knowledge.KnowledgeBaseReindexResult;
import com.platform.application.knowledge.KnowledgeRetrievalService;
import com.platform.langchain4j.integration.StoreMode;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import com.platform.application.environment.EnvironmentVariableService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.domain.ModelConfig;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.integration.ProbeEmbeddingModel;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Vector databases + rerankers end to end (contract v2 §0/§2/§3/§4) on a real Postgres and a real
 * Qdrant: catalog + fields, the per-environment round-trip draft test, save gating (409
 * test_required), secrets never echoed, auth (member 403 on writes, outsider 404), KB repointing
 * (PATCH) with needsReindex, ingestion into Qdrant and retrieval from it, the reranker draft test
 * against that real KB (custom HTTP scoring endpoint served by the JDK HttpServer), attach-to-KB,
 * the merged connections list with per-environment chips, and IN_USE protection.
 * The embedding model is a deterministic {@link ProbeEmbeddingModel} (no provider needed).
 */
@Testcontainers
@SpringBootTest(properties = "platform.public-base-url=http://app.test")
@AutoConfigureMockMvc
class VectorDatabaseAndRerankerIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Container
    static final GenericContainer<?> QDRANT = new GenericContainer<>("qdrant/qdrant:v1.17.1")
            .withExposedPorts(6333, 6334)
            .waitingFor(Wait.forHttp("/readyz").forPort(6333));

    static final String SCORER_KEY = "scorer-key-41bd";
    static HttpServer scorer;

    @MockitoBean EmbeddingModelFactory embeddingModelFactory;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired EnvironmentVariableService environmentVariables;
    @Autowired KnowledgeIngestionService ingestion;
    @Autowired com.platform.application.knowledge.KbUploadStorageService uploads;
    @Autowired KnowledgeRetrievalService retrieval;
    @Autowired KnowledgeBaseRepository knowledgeBases;
    @Autowired JdbcTemplate jdbc;

    PlatformUser owner;
    PlatformUser member;
    PlatformUser outsider;
    UUID projectId;
    UUID mainEnv;
    UUID stagingEnv;
    UUID kbId;

    /** Custom endpoint: scores passages mentioning "returns" highest; requires Bearer SCORER_KEY. */
    @BeforeAll
    static void startScorer() throws Exception {
        scorer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        scorer.createContext("/score", ex -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            String reply;
            int code;
            if (!("Bearer " + SCORER_KEY).equals(auth)) {
                code = 401;
                reply = "{\"error\":\"invalid api key\"}";
            } else {
                JsonNode body = new ObjectMapper().readTree(ex.getRequestBody());
                List<String> scores = new ArrayList<>();
                body.get("documents").forEach(d -> scores.add(d.asText().toLowerCase().contains("return") ? "0.94" : "0.12"));
                code = 200;
                reply = "{\"scores\":[" + String.join(",", scores) + "]}";
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        });
        scorer.start();
    }

    @AfterAll
    static void stopScorer() {
        scorer.stop(0);
    }

    static String qdrantUrl() {
        return "http://" + QDRANT.getHost() + ":" + QDRANT.getMappedPort(6334);
    }

    @BeforeEach
    void setUp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("vd-owner-" + suffix, "vd-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("vd-member-" + suffix, "vd-member-" + suffix + "@acme.test", "Member", "pw", true);
        outsider = users.createUser("vd-out-" + suffix, "vd-out-" + suffix + "@other.test", "Out", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "vd-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);
        projectId = UUID.randomUUID();
        mainEnv = UUID.randomUUID();
        stagingEnv = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Support Bot', ?)", projectId, org.id(),
                "vd-support-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default, created_at) VALUES "
                        + "(?, ?, 'main', 'main', true, now() - interval '1 minute'), (?, ?, 'staging', 'staging', false, now())",
                mainEnv, projectId, stagingEnv, projectId);
        // The scorer key exists only in main: staging must show "no key".
        environmentVariables.create(mainEnv, "SCORER_KEY", SCORER_KEY, true, "test");

        UUID modelConfigId = UUID.randomUUID();
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name) VALUES (?, ?, 'OPENAI', 'probe-embeddings')",
                modelConfigId, projectId);
        when(embeddingModelFactory.createEmbeddingModel(any(ModelConfig.class), anyString())).thenReturn(new ProbeEmbeddingModel(64));
        when(embeddingModelFactory.createEmbeddingModel(any(ModelConfig.class), isNull()))
                .thenReturn(new ProbeEmbeddingModel(64));

        kbId = UUID.randomUUID();
        jdbc.update("INSERT INTO knowledge_bases (id, environment_id, slug, file_path, embedding_model_config_id, sync_status, updated_at) "
                + "VALUES (?, ?, 'help-center', 'knowledge/help-center/kb.yaml', ?, 'CLEAN', now())", kbId, mainEnv, modelConfigId);
        // UPLOADED_OBJECT files must live under the uploads root (ingestion refuses anything else).
        Path doc = Files.createTempFile(Files.createDirectories(uploads.uploadsRoot().resolve(kbId.toString())), "kb-", ".md");
        Files.writeString(doc, "Returns for opened items are accepted within 30 days.\n\n"
                + "Headphone buying guide: pick over-ear for travel.");
        jdbc.update("INSERT INTO kb_sources (id, knowledge_base_id, source_type, uri) VALUES (?, ?, 'UPLOADED_OBJECT', ?)",
                UUID.randomUUID(), kbId, doc.toString());
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    JsonNode call(MockHttpServletRequestBuilder request, PlatformUser user, Object body, int expectedStatus) throws Exception {
        request = request.with(as(user)).with(csrf());
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        String content = result.getResponse().getContentAsString();
        return content.isBlank() ? null : objectMapper.readTree(content);
    }

    ObjectNode qdrantPayload(String mode, String collection) {
        ObjectNode p = objectMapper.createObjectNode();
        p.put("provider", "QDRANT");
        p.put("name", "Qdrant");
        p.putObject("connection").put("url", qdrantUrl()).put("region", "local");
        ObjectNode index = p.putObject("index");
        index.put("mode", mode).put("collectionName", collection).put("dimensions", 64).put("similarity", "COSINE")
                .put("separatePerEnvironment", true);
        index.putArray("metadataFields").addObject().put("name", "locale").put("type", "KEYWORD").put("filterable", true);
        return p;
    }

    /** All of this KB's points in its Qdrant collection (probe search, KB-scoped, everything). */
    List<String> kbPointSourceIds() {
        KnowledgeBaseEntity kb = knowledgeBases.findById(kbId).orElseThrow();
        EmbeddingStore<TextSegment> store = retrieval.storeFor(kb, 0, StoreMode.READ);
        float[] probe = new float[64];
        java.util.Arrays.fill(probe, 0.125f);
        return store.search(EmbeddingSearchRequest.builder().queryEmbedding(Embedding.from(probe)).maxResults(1000).minScore(0.0)
                        .filter(KnowledgeRetrievalService.kbFilter(kb)).build())
                .matches().stream().map(m -> m.embedded().metadata().getString("sourceId")).toList();
    }

    /**
     * VERIFY-round3 "R3 group 1": deleting a source removes its points from Qdrant, reindex is
     * idempotent (no duplicates) and purges orphans left before the fix, and retrieval never
     * returns a deleted source.
     */
    void deletedSourceVectorsAreRemovedAndNeverRetrieved() throws Exception {
        Path warranty = Files.createTempFile(Files.createDirectories(uploads.uploadsRoot().resolve(kbId.toString())), "kb-warranty-", ".md");
        Files.writeString(warranty, "Warranty claims for broken speakers are handled by the manufacturer.");
        UUID warrantyId = UUID.randomUUID();
        jdbc.update("INSERT INTO kb_sources (id, knowledge_base_id, source_type, uri) VALUES (?, ?, 'UPLOADED_OBJECT', ?)",
                warrantyId, kbId, warranty.toString());

        assertThat(ingestion.reindex(kbId, "test").sourcesProcessed()).isEqualTo(2);
        List<String> afterFirst = kbPointSourceIds();
        assertThat(afterFirst).contains(warrantyId.toString());
        // re-ingesting replaces a source's vectors instead of duplicating them
        assertThat(ingestion.reindex(kbId, "test").sourcesProcessed()).isEqualTo(2);
        assertThat(kbPointSourceIds()).hasSameSizeAs(afterFirst);

        // an orphan from before the fix (a source row gone, its point still there) is purged by a reindex
        KnowledgeBaseEntity kbEntity = knowledgeBases.findById(kbId).orElseThrow();
        String ghost = UUID.randomUUID().toString();
        TextSegment orphan = TextSegment.from("Warranty claims ghost text from a deleted handbook.", new dev.langchain4j.data.document.Metadata()
                .put("sourceId", ghost).put("sourceUri", "ghost.md").put(KnowledgeRetrievalService.KB_METADATA_KEY, kbId.toString()));
        retrieval.storeFor(kbEntity, 64, StoreMode.WRITE).add(new ProbeEmbeddingModel(64).embed(orphan).content(), orphan);
        assertThat(kbPointSourceIds()).contains(ghost);
        ingestion.reindex(kbId, "test");
        assertThat(kbPointSourceIds()).doesNotContain(ghost).hasSameSizeAs(afterFirst);

        // DELETE the source: its points leave Qdrant and retrieval no longer returns it
        call(delete("/api/v1/knowledge-bases/" + kbId + "/sources/" + warrantyId), owner, null, 204);
        assertThat(kbPointSourceIds()).isNotEmpty().doesNotContain(warrantyId.toString());
        JsonNode afterDelete = call(post("/api/v1/knowledge-bases/" + kbId + "/test-query"), member,
                objectMapper.createObjectNode().put("query", "warranty claims for broken speakers"), 200);
        for (JsonNode match : afterDelete.path("matches")) {
            assertThat(match.path("sourceId").asText()).isNotEqualTo(warrantyId.toString());
        }
    }

    /**
     * GET .../knowledge-base is read-only: 200 with the JSON body {@code null} for an environment without
     * one (no browser 404 for a normal state), no row or kb.yaml created.
     */
    @Test
    void environmentKnowledgeBaseReadNeverCreatesOne() throws Exception {
        MvcResult missing = mvc.perform(get("/api/v1/environments/" + stagingEnv + "/knowledge-base").with(as(member)))
                .andExpect(status().isOk()).andReturn();
        assertThat(missing.getResponse().getContentAsString()).isEqualTo("null");
        assertThat(missing.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        call(get("/api/v1/environments/" + stagingEnv + "/knowledge-base"), owner, null, 200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_bases WHERE environment_id = ?", Integer.class, stagingEnv))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM environment_documents WHERE environment_id = ? AND path LIKE 'knowledge/%'",
                Integer.class, stagingEnv)).isZero();

        JsonNode existing = call(get("/api/v1/environments/" + mainEnv + "/knowledge-base"), member, null, 200);
        assertThat(existing.path("id").asText()).isEqualTo(kbId.toString());
    }

    @Test
    void vectorDatabase_wizard_save_kb_ingest_rerank_attach() throws Exception {
        String projectBase = "/api/v1/projects/" + projectId;

        // catalog: design order first, then extras alphabetically; fields per provider
        JsonNode catalog = call(get(projectBase + "/connections/catalog?type=VECTOR_DATABASE"), member, null, 200);
        assertThat(List.of(catalog.get(0).path("provider").asText(), catalog.get(1).path("provider").asText(),
                catalog.get(2).path("provider").asText(), catalog.get(3).path("provider").asText()))
                .containsExactly("PINECONE", "QDRANT", "WEAVIATE", "PGVECTOR");
        JsonNode fields = call(get(projectBase + "/vector-databases/catalog/QDRANT/fields"), member, null, 200);
        assertThat(fields.get(0).path("key").asText()).isEqualTo("url");

        // auth: member can't test or create; outsider sees nothing
        ObjectNode payload = qdrantPayload("CREATE", "it-help-center");
        call(post(projectBase + "/vector-databases/test"), member, payload, 403);
        call(get(projectBase + "/vector-databases"), outsider, null, 404);

        // draft round trip: every environment, 6 steps OK
        JsonNode test = call(post(projectBase + "/vector-databases/test"), owner, payload, 200);
        assertThat(test.path("passed").asBoolean()).as(test.toString()).isTrue();
        assertThat(test.path("steps")).hasSize(6);
        assertThat(test.path("steps").get(1).path("results").path(mainEnv.toString()).path("status").asText()).isEqualTo("OK");
        assertThat(test.path("environments").get(1).path("collectionName").asText()).isEqualTo("it-help-center__staging");
        assertThat(test.path("sampleSearch").path("results").get(0).path("expected").asBoolean()).isTrue();

        // EXISTING mode on a missing collection fails cleanly with a problem per environment
        JsonNode missing = call(post(projectBase + "/vector-databases/test"), owner, qdrantPayload("EXISTING", "nope"), 200);
        assertThat(missing.path("passed").asBoolean()).isFalse();
        assertThat(missing.path("steps").get(1).path("results").path(mainEnv.toString()).path("code").asText()).isEqualTo("missing");
        assertThat(missing.path("steps").get(2).path("results").path(mainEnv.toString()).path("status").asText()).isEqualTo("SKIPPED");
        assertThat(missing.path("problems")).hasSize(2);

        // save gating
        JsonNode noTest = call(post(projectBase + "/vector-databases"), owner, payload, 409);
        assertThat(noTest.path("errorCode").asText()).isEqualTo("test_required");
        ObjectNode changed = payload.deepCopy();
        ((ObjectNode) changed.path("index")).put("dimensions", 128);
        changed.put("testRunId", test.path("testRunId").asText());
        call(post(projectBase + "/vector-databases"), owner, changed, 409);
        payload.put("testRunId", test.path("testRunId").asText());
        payload.putObject("useInKnowledge").put("mode", "MOVE").putArray("knowledgeBaseIds").add(kbId.toString());
        JsonNode created = call(post(projectBase + "/vector-databases"), owner, payload, 201);
        String dbId = created.path("id").asText();
        assertThat(created.path("environments")).hasSize(2);
        assertThat(created.has("secretValue")).isFalse();

        // MOVE repointed the KB (gitless project → direct). Changing the store flags needsReindex and
        // triggers the same best-effort reindex an embedding-model change does; it succeeded, so the flag is clear.
        JsonNode kb = call(get("/api/v1/environments/" + mainEnv + "/knowledge-bases/" + kbId), member, null, 200);
        assertThat(kb.path("vectorDatabaseId").asText()).isEqualTo(dbId);
        assertThat(kb.path("needsReindex").asBoolean()).isFalse();
        assertThat(kb.path("lastRefreshedAt").isNull()).isFalse();

        // ingestion writes into Qdrant (collection it-help-center__main), then the KB is clean again
        KnowledgeBaseReindexResult reindex = ingestion.reindex(kbId, "test");
        assertThat(reindex.status()).as(reindex.errors().toString()).isEqualTo("completed");
        assertThat(reindex.sourcesProcessed()).isEqualTo(1);
        kb = call(get("/api/v1/environments/" + mainEnv + "/knowledge-bases/" + kbId), member, null, 200);
        assertThat(kb.path("needsReindex").asBoolean()).isFalse();

        // retrieval reads from Qdrant (KB-scoped)
        JsonNode query = call(post("/api/v1/knowledge-bases/" + kbId + "/test-query"), member,
                objectMapper.createObjectNode().put("query", "returns for opened items"), 200);
        assertThat(query.path("matches")).isNotEmpty();

        deletedSourceVectorsAreRemovedAndNeverRetrieved();

        // reranker draft test against the real KB, with the key from main
        ObjectNode reranker = objectMapper.createObjectNode();
        reranker.put("provider", "CUSTOM_HTTP").put("name", "Scorer").put("credentialRef", "secrets.SCORER_KEY")
                .put("candidates", 10).put("keepTop", 3).put("minScore", 0.3);
        reranker.putObject("config").put("url", "http://127.0.0.1:" + scorer.getAddress().getPort() + "/score");
        ObjectNode rerankTest = reranker.deepCopy();
        rerankTest.put("question", "Can I return headphones I've already opened?").put("knowledgeBaseId", kbId.toString());
        JsonNode rt = call(post(projectBase + "/rerankers/test"), owner, rerankTest, 200);
        assertThat(rt.path("passed").asBoolean()).as(rt.toString()).isTrue();
        assertThat(rt.path("after").get(0).path("title").asText()).contains("Returns");
        assertThat(rt.path("after").get(0).path("score").asDouble()).isEqualTo(0.94);
        assertThat(rt.path("summary").asText()).isNotBlank();

        // a wrong pasted key fails cleanly with 401
        ObjectNode badKey = rerankTest.deepCopy();
        badKey.put("secretValue", "wrong-key");
        JsonNode bad = call(post(projectBase + "/rerankers/test"), owner, badKey, 200);
        assertThat(bad.path("passed").asBoolean()).isFalse();
        assertThat(bad.path("message").asText()).isEqualTo("401 Unauthorized — check the API key");

        // Credentials step: verify-credentials scores one tiny pair (ADMIN-only)
        JsonNode verified = call(post(projectBase + "/rerankers/verify-credentials"), owner, reranker, 200);
        assertThat(verified.path("ok").asBoolean()).as(verified.toString()).isTrue();
        assertThat(verified.path("message").asText()).isEqualTo("Key verified");
        assertThat(verified.path("keyHint").asText()).startsWith("••••");
        JsonNode verifyBad = call(post(projectBase + "/rerankers/verify-credentials"), owner,
                reranker.deepCopy().put("secretValue", "wrong-key"), 200);
        assertThat(verifyBad.path("ok").asBoolean()).isFalse();
        assertThat(verifyBad.path("message").asText()).isEqualTo("401 Unauthorized — check the API key");
        call(post(projectBase + "/rerankers/verify-credentials"), member, reranker, 403);

        // save + attach to the KB
        reranker.put("testRunId", rt.path("testRunId").asText());
        reranker.putArray("attachKnowledgeBaseIds").add(kbId.toString());
        JsonNode savedReranker = call(post(projectBase + "/rerankers"), owner, reranker, 201);
        kb = call(get("/api/v1/environments/" + mainEnv + "/knowledge-bases/" + kbId), member, null, 200);
        assertThat(kb.path("retrieval").path("rerankerId").asText()).isEqualTo(savedReranker.path("id").asText());
        assertThat(kb.path("retrieval").path("rerankKeepTop").asInt()).isEqualTo(3);

        // runtime retrieval reranks through the attached reranker (credential resolved in main)
        JsonNode reranked = call(post("/api/v1/knowledge-bases/" + kbId + "/test-query"), member,
                objectMapper.createObjectNode().put("query", "Can I return opened headphones?").put("compare", true), 200);
        assertThat(reranked.path("reranked").asBoolean()).as(reranked.toString()).isTrue();
        assertThat(reranked.path("after").get(0).path("text").asText()).contains("Returns");

        // merged list: both connections; reranker chips show staging · no key
        JsonNode list = call(get(projectBase + "/connections"), member, null, 200);
        JsonNode rerankerRow = null;
        for (JsonNode row : list) {
            if ("RERANKER".equals(row.path("type").asText())) {
                rerankerRow = row;
            }
        }
        assertThat(rerankerRow).isNotNull();
        assertThat(rerankerRow.path("environments").get(1).path("problem").asText()).isEqualTo("no key");
        assertThat(rerankerRow.path("action").asText()).isEqualTo("FIX");

        // KB settings PATCH round trip (retrieval) + IN_USE protection
        ObjectNode patchBody = objectMapper.createObjectNode();
        patchBody.putObject("retrieval").put("topK", 7).put("rerankerId", savedReranker.path("id").asText()).put("rerankCandidates", 20);
        call(patch("/api/v1/environments/" + mainEnv + "/knowledge-bases/" + kbId), owner, patchBody, 200);
        kb = call(get("/api/v1/environments/" + mainEnv + "/knowledge-bases/" + kbId), member, null, 200);
        assertThat(kb.path("retrieval").path("topK").asInt()).isEqualTo(7);
        assertThat(kb.path("retrieval").path("rerankCandidates").asInt()).isEqualTo(20);
        JsonNode inUse = call(delete("/api/v1/vector-databases/" + dbId), owner, null, 409);
        assertThat(inUse.path("errorCode").asText()).isEqualTo("IN_USE");
        call(delete("/api/v1/rerankers/" + savedReranker.path("id").asText()), member, null, 403);
    }
}
