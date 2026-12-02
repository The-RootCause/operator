package com.platform.gitless;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.gitless.GitlessRepositoryBackfill;
import com.platform.application.gitless.GitlessRepositoryService;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.UserAccountService;
import com.platform.application.merge.EnvironmentMergeQueryService;
import com.platform.application.merge.MergeExecutionResult;
import com.platform.application.merge.MergePreviewEntry;
import com.platform.application.merge.MergePreviewResult;
import com.platform.application.gitwrite.ProtectedEnvironmentException;
import com.platform.application.environment.EnvironmentProtectionService;
import com.platform.application.environment.EnvironmentService;
import com.platform.application.environment.EnvironmentSummary;
import com.platform.application.environment.EnvironmentVariableService;
import com.platform.application.environment.EnvironmentVariableSummary;
import com.platform.application.knowledge.KnowledgeBaseDetail;
import com.platform.application.knowledge.KnowledgeBaseQueryService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.application.environment.StateVariableService;
import com.platform.application.sync.SyncConflictService;
import com.platform.application.runtime.EnvironmentVersionResolver;
import com.platform.application.skill.SkillService;
import com.platform.application.skill.SkillViews;
import com.platform.domain.ToolKind;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Gitless projects as a virtual repository (docs/gitless.md), end to end against Postgres: UI
 * writes land as documents through the git change path (blob-sha version tokens, STALE_BASE), a
 * fork copies the files and records merge bases, merges are field-level 3-way merges of canonical
 * documents applied by syncing the target from its files (relations, skills with references,
 * declarations), conflicts resolve, and the V13_2 backfill renders documents for rows written
 * before the virtual repository existed and converts old fork snapshots into merge bases.
 */
@Testcontainers
@SpringBootTest
class GitlessVirtualRepositoryIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired GitChangeProposalService changes;
    @Autowired EnvironmentService environments;
    @Autowired EnvironmentProtectionService protection;
    @Autowired EnvironmentMergeQueryService merges;
    @Autowired SyncConflictService conflicts;
    @Autowired StateVariableService stateVariables;
    @Autowired EnvironmentVariableService variables;
    @Autowired SkillService skills;
    @Autowired GitlessRepositoryService repositories;
    @Autowired KnowledgeBaseQueryService knowledgeBases;
    @Autowired GitlessRepositoryBackfill backfill;
    @Autowired com.platform.application.gitless.GitlessRepositoryAdapter gitlessRepository;
    @Autowired EnvironmentVersionResolver versions;
    @Autowired AgentRepository agents;
    @Autowired ToolRepository tools;

    UUID orgId;
    UUID projectId;
    UUID mainId;
    String actor;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        PlatformUser owner = users.createUser("gl-owner-" + suffix, "gl-owner-" + suffix + "@example.test", "Owner", "pw", true);
        actor = owner.id().toString();
        OrganizationSummary org = orgs.create("Org " + suffix, "gl-org-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), owner.id(), OrgRole.OWNER);
        orgId = org.id();
        projectId = UUID.randomUUID();
        mainId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, orgId, "bot-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                mainId, projectId);
        changes.getOrCreateMainAgent(mainId, actor);
    }

    @Test
    void writesForkMergeConflictsAndDeclarationsGoThroughTheVirtualRepository() {
        // ---- writes land as documents, anchored to their blob sha
        UUID lookupId = changes.proposeNewTool(mainId, tool("lookup"), actor).id();
        UUID helperId = changes.proposeNewAgent(mainId,
                new GitChangeProposalService.NewAgentInput("Helper", "Helps", "Be brief.", null, List.of("lookup"), null, null, null, null), actor).id();
        stateVariables.create(mainId, "tier", "STRING", "Customer tier", objectMapper.valueToTree("silver"), actor);
        variables.create(mainId, "ORDERS_API_URL", "https://orders.example.test", false, "string", "Orders API", actor);
        variables.create(mainId, "ORDERS_API_TOKEN", "fake-token-for-tests", true, actor);

        Map<String, String> mainFiles = repositories.files(mainId);
        assertThat(mainFiles).containsKeys("tools/lookup/tool.yaml", "agents/helper/agent.yaml", "agents/oracle/agent.yaml",
                "state/variables.yaml", "variables.yaml");
        assertThat(mainFiles.get("agents/helper/agent.yaml")).contains("tools:").contains("lookup");
        // The main agent set at creation is declared in project.yaml.
        assertThat(mainFiles.get("project.yaml")).isEqualTo("main_agent: oracle\n");
        assertThat(mainFiles.get("variables.yaml")).contains("ORDERS_API_TOKEN").contains("secret: true")
                .doesNotContain("fake-token-for-tests").doesNotContain("orders.example.test");
        String helperBlob = blob(mainId, "agents/helper/agent.yaml");
        assertThat(agents.findById(helperId).orElseThrow().getSourceBlobSha()).isEqualTo(helperBlob);

        // ---- version tokens: a stale base is a 409, the current one writes; the version id moves
        String versionBefore = versions.versionId(mainId);
        ChangeProposalResult stale = changes.proposeAgentChange(mainId, helperId,
                new GitChangeProposalService.AgentChangeInput("Helper", "Helps", "Stale edit", null, null, null, null, null, null), "not-the-blob", actor);
        assertThat(stale).isInstanceOf(ChangeProposalResult.StaleBase.class);
        ChangeProposalResult written = changes.proposeAgentChange(mainId, helperId,
                new GitChangeProposalService.AgentChangeInput("Helper", "Helps", "Be brief and kind.", null, null, null, null, null, null), helperBlob, actor);
        assertThat(written).isInstanceOf(ChangeProposalResult.DirectCommit.class);
        assertThat(((ChangeProposalResult.DirectCommit) written).newBlobSha()).isEqualTo(blob(mainId, "agents/helper/agent.yaml"));
        assertThat(versions.versionId(mainId)).isNotEqualTo(versionBefore);

        // ---- fork: files copied, merge bases recorded, index synced, secret values not copied
        EnvironmentSummary feature = environments.create(projectId, "Feature", "feature", null, mainId, actor);
        UUID featureId = feature.id();
        assertThat(repositories.files(featureId)).isEqualTo(repositories.files(mainId));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM environment_merge_bases WHERE child_environment_id = ? AND parent_environment_id = ?",
                Integer.class, featureId, mainId)).isGreaterThanOrEqualTo(5);
        UUID featureHelper = agents.findByEnvironmentIdAndSlug(featureId, "helper").orElseThrow().getId();
        assertThat(grants(featureHelper)).containsExactly("lookup");
        assertThat(variables.listByEnvironment(featureId)).filteredOn(v -> v.key().equals("ORDERS_API_TOKEN"))
                .singleElement().satisfies(v -> assertThat(v.needsValue()).isTrue());
        assertThat(stateVariables.listByEnvironment(featureId)).extracting(s -> s.key()).containsExactly("tier");
        assertThat(merges.mergeTargets(featureId)).extracting(EnvironmentMergeQueryService.MergeTarget::relation).containsExactly("PARENT");

        // ---- edits on both sides of the same agent (different fields) + new definitions in the fork
        UUID mainHelperTool = lookupId;
        changes.proposeAgentChange(mainId, helperId,
                new GitChangeProposalService.AgentChangeInput("Helper", "Helps customers", "Be brief and kind.", null, null, null, null, null, null),
                blob(mainId, "agents/helper/agent.yaml"), actor);
        changes.proposeNewTool(featureId, tool("search"), actor);
        changes.proposeAgentChange(featureId, featureHelper,
                new GitChangeProposalService.AgentChangeInput("Helper", "Helps", "Answer with sources.", null, List.of("lookup", "search"), null, null, null, null),
                blob(featureId, "agents/helper/agent.yaml"), actor);
        skills.create(featureId, new SkillViews.SkillWriteRequest("tone", "Tone", "Voice and tone", "Be warm.", List.of("search"),
                Map.of(), List.of(new SkillViews.SkillReference("examples.md", "Hello there!"))), actor);
        UUID tierId = stateVariables.listByEnvironment(featureId).get(0).id();
        stateVariables.update(featureId, tierId, "tier", "STRING", "Customer tier", objectMapper.valueToTree("gold"), actor);

        MergePreviewResult preview = merges.previewMerge(featureId, mainId);
        // Git semantics in definitions: the feature changed helper + added search/tone + changed the
        // state declarations; main changed helper's description. Both moved: diverged, yet clean.
        assertThat(preview.aheadBy()).isEqualTo(preview.changedFiles().size()).isGreaterThanOrEqualTo(4);
        assertThat(preview.behindBy()).isEqualTo(1); // main's description edit
        assertThat(preview.diverged()).isTrue();
        assertThat(preview.autoMergeable()).isTrue();
        MergePreviewEntry helperEntry = preview.entries().stream().filter(e -> e.slug().equals("helper")).findFirst().orElseThrow();
        assertThat(helperEntry.action()).isEqualTo("MODIFIED");
        // Field-level merge: main's kept description is not a change; the instructions and the new grant are.
        assertThat(helperEntry.changes()).extracting(MergePreviewEntry.FieldChange::path)
                .containsExactlyInAnyOrder("instructions", "tools/search");
        assertThat(preview.entries()).extracting(MergePreviewEntry::entityType, MergePreviewEntry::slug, MergePreviewEntry::action)
                .contains(org.assertj.core.groups.Tuple.tuple("tool", "search", "ADDED"),
                        org.assertj.core.groups.Tuple.tuple("skill", "tone", "ADDED"),
                        org.assertj.core.groups.Tuple.tuple("state_variables", "stateVariables", "MODIFIED"));

        MergeExecutionResult merged = merges.executeMerge(featureId, mainId, false, actor);
        assertThat(merged).isInstanceOf(MergeExecutionResult.Succeeded.class);
        assertThat(((MergeExecutionResult.Succeeded) merged).mergeCommitSha()).startsWith("gitless:");
        var mainHelper = agents.findById(helperId).orElseThrow();
        assertThat(mainHelper.getDescription()).isEqualTo("Helps customers");
        assertThat(mainHelper.getInstructionsText()).isEqualTo("Answer with sources.");
        assertThat(grants(helperId)).containsExactlyInAnyOrder("lookup", "search");
        assertThat(mainHelper.getSourceBlobSha()).isEqualTo(blob(mainId, "agents/helper/agent.yaml"));
        assertThat(repositories.files(mainId)).containsKeys("skills/tone/SKILL.md", "skills/tone/references/examples.md");
        assertThat(jdbc.queryForObject("SELECT reference_files::text FROM skills WHERE environment_id = ? AND slug = 'tone'",
                String.class, mainId)).contains("examples.md");
        assertThat(stateVariables.listByEnvironment(mainId).get(0).defaultValue().asText()).isEqualTo("gold");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'MERGE_APPLY' AND entity_type = 'AgentToolGrants' "
                + "AND environment_id = ?", Integer.class, mainId)).isEqualTo(1);
        assertThat(tools.findByEnvironmentIdAndSlug(mainId, "search")).isPresent();
        assertThat(mainHelperTool).isNotNull();

        // Nothing left to merge either way except main's own description edit.
        MergePreviewResult after = merges.previewMerge(featureId, mainId);
        assertThat(after.entries()).isEmpty();
        assertThat(after.aheadBy()).isZero();
        assertThat(after.behindBy()).isEqualTo(1); // main's helper still has its own description edit
        assertThat(after.diverged()).isFalse();
        MergePreviewResult back = merges.previewMerge(mainId, featureId);
        assertThat(back.aheadBy()).isEqualTo(1);
        assertThat(back.behindBy()).isZero();
        assertThat(back.entries()).singleElement().satisfies(e -> assertThat(e.changes())
                .extracting(MergePreviewEntry.FieldChange::path).containsExactly("description"));
        assertThat(merges.executeMerge(mainId, featureId, false, actor)).isInstanceOf(MergeExecutionResult.Succeeded.class);
        assertThat(agents.findById(featureHelper).orElseThrow().getDescription()).isEqualTo("Helps customers");

        // ---- the same field changed differently: a conflict, resolved with the source's value
        changes.proposeAgentChange(mainId, helperId, new GitChangeProposalService.AgentChangeInput("Helper", "Helps customers",
                "Main's wording.", null, null, null, null, null, null), blob(mainId, "agents/helper/agent.yaml"), actor);
        changes.proposeAgentChange(featureId, featureHelper, new GitChangeProposalService.AgentChangeInput("Helper", "Helps customers",
                "Feature's wording.", null, null, null, null, null, null), blob(featureId, "agents/helper/agent.yaml"), actor);
        MergePreviewResult conflicted = merges.previewMerge(featureId, mainId);
        assertThat(conflicted.aheadBy()).isEqualTo(1);
        assertThat(conflicted.behindBy()).isEqualTo(1); // a conflicting target change still counts (was 0)
        assertThat(conflicted.diverged()).isTrue();
        assertThat(conflicted.autoMergeable()).isFalse();
        MergePreviewEntry conflict = conflicted.entries().stream().filter(e -> e.action().equals("CONFLICT")).findFirst().orElseThrow();
        assertThat(conflict.conflicts()).extracting(MergePreviewEntry.FieldConflict::path).containsExactly("instructions");
        assertThat(merges.executeMerge(featureId, mainId, false, actor)).isInstanceOf(MergeExecutionResult.Conflict.class);
        assertThat(agents.findById(helperId).orElseThrow().getInstructionsText()).isEqualTo("Main's wording.");

        SyncConflictService.ConflictSummary open = conflicts.listOpen(mainId).stream()
                .filter(c -> "helper".equals(c.gitless().path("slug").asText())).findFirst().orElseThrow();
        conflicts.resolve(open.id(), "keep-source", List.of(), actor);
        assertThat(merges.executeMerge(featureId, mainId, false, actor)).isInstanceOf(MergeExecutionResult.Succeeded.class);
        assertThat(agents.findById(helperId).orElseThrow().getInstructionsText()).isEqualTo("Feature's wording.");

        // ---- a definition deleted in the fork is deleted in the target by the merge
        UUID featureSearch = tools.findByEnvironmentIdAndSlug(featureId, "search").orElseThrow().getId();
        changes.proposeAgentChange(featureId, featureHelper, new GitChangeProposalService.AgentChangeInput("Helper", "Helps customers",
                "Feature's wording.", null, List.of("lookup"), null, null, null, null), blob(featureId, "agents/helper/agent.yaml"), actor);
        changes.deleteTool(featureId, featureSearch, actor);
        assertThat(merges.executeMerge(featureId, mainId, false, actor)).isInstanceOf(MergeExecutionResult.Succeeded.class);
        assertThat(tools.findByEnvironmentIdAndSlug(mainId, "search")).isEmpty();
        assertThat(repositories.files(mainId)).doesNotContainKey("tools/search/tool.yaml");
        assertThat(grants(helperId)).containsExactly("lookup");

        // ---- reading the environment's knowledge base never creates one (definitions only come from writes)
        Map<String, String> beforeRead = repositories.files(mainId);
        assertThat(knowledgeBases.findForEnvironment(mainId)).isEmpty();
        assertThat(repositories.files(mainId)).isEqualTo(beforeRead);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_bases WHERE environment_id = ?", Integer.class, mainId)).isZero();

        // ---- deleting a knowledge base removes its kb.yaml (the next sync must not re-create it)
        UUID kbId = changes.proposeNewKnowledgeBase(mainId,
                new GitChangeProposalService.NewKnowledgeBaseInput("Knowledge Base", null, null), actor).id();
        String kbPath = jdbc.queryForObject("SELECT file_path FROM knowledge_bases WHERE id = ?", String.class, kbId);
        assertThat(repositories.files(mainId)).containsKey(kbPath);
        assertThat(knowledgeBases.findForEnvironment(mainId)).get().extracting(KnowledgeBaseDetail::id).isEqualTo(kbId);
        assertThat(changes.deleteKnowledgeBase(mainId, kbId, actor)).isInstanceOf(ChangeProposalResult.DirectCommit.class);
        assertThat(repositories.files(mainId)).doesNotContainKey(kbPath);
        repositories.indexAll(mainId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_bases WHERE environment_id = ?", Integer.class, mainId)).isZero();
    }

    @Test
    void previewReportsAheadBehindAndDivergedWithGitSemantics() {
        UUID mainHelper = changes.proposeNewAgent(mainId,
                new GitChangeProposalService.NewAgentInput("Helper", "Helps", "Be brief.", null, List.of(), null, null, null, null), actor).id();
        UUID mainOracle = agents.findByEnvironmentIdAndSlug(mainId, "oracle").orElseThrow().getId();
        UUID stagingId = environments.create(projectId, "Staging", "staging", null, mainId, actor).id();
        UUID stagingHelper = agents.findByEnvironmentIdAndSlug(stagingId, "helper").orElseThrow().getId();

        // Only staging changed: ahead, not behind.
        changes.proposeAgentChange(stagingId, stagingHelper, new GitChangeProposalService.AgentChangeInput("Helper", "Helps",
                "Staging wording.", null, null, null, null, null, null), blob(stagingId, "agents/helper/agent.yaml"), actor);
        MergePreviewResult ahead = merges.previewMerge(stagingId, mainId);
        assertThat(ahead.aheadBy()).isEqualTo(1);
        assertThat(ahead.behindBy()).isZero();
        assertThat(ahead.diverged()).isFalse();

        // Main changed another agent: both sides moved since the fork.
        String oracleName = agents.findById(mainOracle).orElseThrow().getName();
        changes.proposeAgentChange(mainId, mainOracle, new GitChangeProposalService.AgentChangeInput(oracleName, "Routes requests",
                "Main's routing rules.", null, null, null, null, null, null), blob(mainId, "agents/oracle/agent.yaml"), actor);
        MergePreviewResult diverged = merges.previewMerge(stagingId, mainId);
        assertThat(diverged.aheadBy()).isEqualTo(1);
        assertThat(diverged.behindBy()).isEqualTo(1);
        assertThat(diverged.diverged()).isTrue();
        assertThat(diverged.autoMergeable()).isTrue();
        // The reverse direction mirrors it.
        MergePreviewResult reverse = merges.previewMerge(mainId, stagingId);
        assertThat(reverse.aheadBy()).isEqualTo(1);
        assertThat(reverse.behindBy()).isEqualTo(1);
        assertThat(reverse.diverged()).isTrue();

        // Main also changed the same field of the same agent: a conflict, still counted as behind.
        changes.proposeAgentChange(mainId, mainHelper, new GitChangeProposalService.AgentChangeInput("Helper", "Helps",
                "Main wording.", null, null, null, null, null, null), blob(mainId, "agents/helper/agent.yaml"), actor);
        MergePreviewResult conflicted = merges.previewMerge(stagingId, mainId);
        assertThat(conflicted.aheadBy()).isEqualTo(1);
        assertThat(conflicted.behindBy()).isEqualTo(2);
        assertThat(conflicted.diverged()).isTrue();
        assertThat(conflicted.autoMergeable()).isFalse();

        // The virtual repository's compare (base = main, head = staging) agrees.
        var compare = gitlessRepository.compareRefs(new com.platform.sync.git.GitRepoRef("gitless", projectId.toString()),
                "main", "staging");
        assertThat(compare.aheadBy()).isEqualTo(1);
        assertThat(compare.behindBy()).isEqualTo(2);
        assertThat(compare.changedFilePaths()).contains("agents/helper/agent.yaml", "agents/oracle/agent.yaml");
    }

    @Test
    void aProtectedEnvironmentRefusesUiWritesButTakesMerges() {
        UUID helperId = changes.proposeNewAgent(mainId,
                new GitChangeProposalService.NewAgentInput("Helper", "Helps", "Be brief.", null, List.of(), null, null, null, null), actor).id();
        UUID featureId = environments.create(projectId, "Feature", "feature", null, mainId, actor).id();
        EnvironmentSummary protectedMain = protection.setProtected(mainId, true, actor);
        assertThat(protectedMain.isProtected()).isTrue();
        assertThat(jdbc.queryForObject("SELECT organization_id FROM audit_log WHERE action = 'environment.protection.changed' "
                + "AND environment_id = ?", UUID.class, mainId)).isEqualTo(orgId);

        // ---- UI writes into the protected environment are refused, nothing changes
        Map<String, String> before = repositories.files(mainId);
        String helperBlob = blob(mainId, "agents/helper/agent.yaml");
        assertThatThrownBy(() -> changes.proposeAgentChange(mainId, helperId,
                new GitChangeProposalService.AgentChangeInput("Helper", "Helps", "Direct edit.", null, null, null, null, null, null), helperBlob, actor))
                .isInstanceOf(ProtectedEnvironmentException.class);
        assertThatThrownBy(() -> changes.proposeNewTool(mainId, tool("lookup"), actor))
                .isInstanceOf(ProtectedEnvironmentException.class);
        assertThatThrownBy(() -> stateVariables.create(mainId, "tier", "STRING", null, null, actor))
                .isInstanceOf(ProtectedEnvironmentException.class);
        assertThat(tools.findByEnvironmentIdAndSlug(mainId, "lookup")).isEmpty();
        assertThat(stateVariables.listByEnvironment(mainId)).isEmpty();
        assertThat(repositories.files(mainId)).isEqualTo(before);

        // ---- the same change made in the fork arrives by a merge
        UUID featureHelper = agents.findByEnvironmentIdAndSlug(featureId, "helper").orElseThrow().getId();
        changes.proposeNewTool(featureId, tool("lookup"), actor);
        changes.proposeAgentChange(featureId, featureHelper, new GitChangeProposalService.AgentChangeInput("Helper", "Helps",
                "Merged edit.", null, List.of("lookup"), null, null, null, null), blob(featureId, "agents/helper/agent.yaml"), actor);
        assertThat(merges.executeMerge(featureId, mainId, false, actor)).isInstanceOf(MergeExecutionResult.Succeeded.class);
        assertThat(agents.findById(helperId).orElseThrow().getInstructionsText()).isEqualTo("Merged edit.");
        assertThat(tools.findByEnvironmentIdAndSlug(mainId, "lookup")).isPresent();
        assertThat(grants(helperId)).containsExactly("lookup");

        // ---- opening it again allows direct writes
        protection.setProtected(mainId, false, actor);
        assertThat(changes.proposeAgentChange(mainId, helperId, new GitChangeProposalService.AgentChangeInput("Helper", "Helps",
                "Direct edit.", null, null, null, null, null, null), blob(mainId, "agents/helper/agent.yaml"), actor))
                .isInstanceOf(ChangeProposalResult.DirectCommit.class);
    }

    @Test
    void backfillRendersDocumentsForRowsAndConvertsForkSnapshots() {
        // Rows written before the virtual repository existed: no documents, an old fork snapshot.
        UUID legacyEnv = UUID.randomUUID();
        UUID parentTool = UUID.randomUUID();
        UUID childTool = UUID.randomUUID();
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default, forked_from_environment_id) "
                + "VALUES (?, ?, 'legacy', 'legacy', false, ?)", legacyEnv, projectId, mainId);
        jdbc.update("INSERT INTO tools (id, environment_id, slug, file_path, kind, description, json_schema, implementation_binding, "
                + "param_bindings) VALUES (?, ?, 'weather', 'tools/weather/tool.yaml', 'HTTP', 'Weather', '{}'::jsonb, '{}'::jsonb, '{}'::jsonb)",
                parentTool, mainId);
        jdbc.update("INSERT INTO tools (id, environment_id, slug, file_path, kind, description, json_schema, implementation_binding, "
                + "param_bindings) VALUES (?, ?, 'weather', 'tools/weather/tool.yaml', 'HTTP', 'Weather', '{}'::jsonb, '{}'::jsonb, '{}'::jsonb)",
                childTool, legacyEnv);
        jdbc.update("DELETE FROM environment_documents WHERE environment_id = ?", mainId);
        jdbc.update("INSERT INTO environment_fork_snapshots (id, environment_id, source_environment_id, entity_type, entity_id, "
                + "source_entity_id, content_hash, content, created_at) VALUES (?, ?, ?, 'TOOL', ?, ?, 'old-hash', '{}'::jsonb, now())",
                UUID.randomUUID(), legacyEnv, mainId, childTool, parentTool);

        backfill.backfill();

        assertThat(repositories.files(mainId)).containsKeys("tools/weather/tool.yaml", "agents/oracle/agent.yaml");
        assertThat(repositories.files(legacyEnv)).containsKey("tools/weather/tool.yaml");
        assertThat(tools.findById(childTool).orElseThrow().getSourceBlobSha()).isEqualTo(blob(legacyEnv, "tools/weather/tool.yaml"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM environment_fork_snapshots WHERE environment_id = ?", Integer.class, legacyEnv))
                .isZero();
        JsonNode base = objectMapper.valueToTree(jdbc.queryForObject("SELECT content::text FROM environment_merge_bases "
                + "WHERE child_environment_id = ? AND parent_environment_id = ? AND path = 'tools/weather/tool.yaml'", String.class,
                legacyEnv, mainId));
        assertThat(base.asText()).contains("Weather");
        // Both sides equal the converted base: nothing to merge.
        assertThat(merges.previewMerge(legacyEnv, mainId).entries()).isEmpty();
        // Idempotent.
        backfill.backfill();
        assertThat(repositories.files(legacyEnv)).hasSize(1);
    }

    private static GitChangeProposalService.NewToolInput tool(String name) {
        return new GitChangeProposalService.NewToolInput(name, "Looks things up", ToolKind.HTTP,
                Map.of("type", "object", "properties", Map.of("q", Map.of("type", "string"))),
                Map.of("method", "GET", "url", "https://api.example.test/" + name), Map.of(), null);
    }

    private String blob(UUID environmentId, String path) {
        return jdbc.queryForObject("SELECT blob_sha FROM environment_documents WHERE environment_id = ? AND path = ?",
                String.class, environmentId, path);
    }

    private List<String> grants(UUID agentId) {
        return jdbc.queryForList("SELECT t.slug FROM agent_tool_grants g JOIN tools t ON t.id = g.tool_id WHERE g.agent_id = ? ORDER BY t.slug",
                String.class, agentId);
    }
}
