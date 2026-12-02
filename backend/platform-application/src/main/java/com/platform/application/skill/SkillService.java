package com.platform.application.skill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.definition.SkillDefinitionType;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitRefs;
import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.GitRef;
import com.platform.domain.SyncStatus;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.langchain4j.runtime.AgentSkillOptions;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.entity.SkillEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.SkillRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.ConflictKind;
import com.platform.sync.ConflictNotification;
import com.platform.sync.ConflictNotificationPort;
import com.platform.sync.ParsedSkill;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.definition.SkillDefinitionKind;
import com.platform.sync.parsing.SkillMarkdown;
import com.platform.sync.serialize.YamlEntitySerializer;
import com.platform.sync.write.GitWriteService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The environment's skills library (docs/skills.md): {@code skills/<slug>/SKILL.md} +
 * {@code references/*.md}. Writes follow the same change path as every git-tracked definition —
 * gitless: the row directly (optimistic version token); git: one commit (or one pull request on a
 * protected branch) covering the SKILL.md and its references, served rows unchanged until a pull
 * request merges. The slug is immutable. Every write is audited with the environment's org.
 */
@Service
public class SkillService {

    static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
    static final Pattern TOOL_REF = Pattern.compile("^[A-Za-z0-9_.:-]{1,120}$");
    static final int MAX_NAME = 120;
    static final int MAX_DESCRIPTION = 1024;
    static final int MAX_TEXT = 100_000;
    static final int MAX_REFERENCES = 20;
    private static final Set<String> MODELED_KEYS = Set.of("id", "name", "description", "allowed-tools");

    private final SkillRepository skills;
    private final EnvironmentRepository environments;
    private final ProjectRepository projects;
    private final AgentRepository agents;
    private final AgentToolGrantRepository grants;
    private final ToolRepository tools;
    private final SkillDefinitionType skillType;
    private final YamlEntitySerializer serializer;
    private final GitWriteService gitWriteService;
    private final ConflictNotificationPort conflicts;
    private final AuditService audit;
    private final ObjectMapper objectMapper;

    public SkillService(SkillRepository skills, EnvironmentRepository environments, ProjectRepository projects,
                        AgentRepository agents, AgentToolGrantRepository grants, ToolRepository tools,
                        SkillDefinitionType skillType, YamlEntitySerializer serializer, GitWriteService gitWriteService,
                        ConflictNotificationPort conflicts, AuditService audit, ObjectMapper objectMapper) {
        this.skills = skills;
        this.environments = environments;
        this.projects = projects;
        this.agents = agents;
        this.grants = grants;
        this.tools = tools;
        this.skillType = skillType;
        this.serializer = serializer;
        this.gitWriteService = gitWriteService;
        this.conflicts = conflicts;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    /** A create's id plus the write outcome. */
    public record Created(UUID id, ChangeProposalResult change) {
    }

    // ------------------------------------------------------------------ reads

    public List<SkillViews.SkillSummary> list(UUID environmentId) {
        requireEnvironment(environmentId);
        return skills.findByEnvironmentIdOrderBySlugAsc(environmentId).stream().map(this::summary).toList();
    }

    public SkillViews.SkillDetail get(UUID environmentId, UUID skillId) {
        return detail(require(environmentId, skillId));
    }

    /** Agents referencing the skill (runtime.skills) that lack tools its allowed-tools names. */
    public List<SkillViews.ToolGap> toolGaps(UUID environmentId, UUID skillId) {
        SkillEntity skill = require(environmentId, skillId);
        List<String> named = SkillDefinitionType.allowedTools(skill);
        List<SkillViews.ToolGap> out = new ArrayList<>();
        if (named.isEmpty()) {
            return out;
        }
        for (AgentEntity agent : agents.findByEnvironmentId(environmentId)) {
            AgentRuntimeOptions options = AgentRuntimeOptions.lenient(agent.getRuntimeOptions());
            if (options.hasSkills() && options.skills().librarySlugs().contains(skill.getSlug())) {
                List<String> missing = missingTools(agent, named);
                if (!missing.isEmpty()) {
                    out.add(new SkillViews.ToolGap(agent.getId(), agent.getSlug(), agent.getName(), missing));
                }
            }
        }
        return out;
    }

    /** The agent's {@code runtime.skills} resolved against the library, with each skill's tool gap. */
    public List<SkillViews.AgentSkillView> agentSkills(UUID environmentId, UUID agentId) {
        AgentEntity agent = agents.findById(agentId).filter(a -> a.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + agentId));
        AgentRuntimeOptions options = AgentRuntimeOptions.lenient(agent.getRuntimeOptions());
        List<SkillViews.AgentSkillView> out = new ArrayList<>();
        if (!options.hasSkills()) {
            return out;
        }
        for (var item : options.skills().items()) {
            if (item instanceof AgentSkillOptions.Inline inline) {
                out.add(new SkillViews.AgentSkillView("inline:" + inline.name(), null, inline.name(), inline.description(),
                        "INLINE", true, List.of()));
                continue;
            }
            String slug = item.name();
            var skill = skills.findByEnvironmentIdAndSlug(environmentId, slug);
            out.add(skill.map(s -> new SkillViews.AgentSkillView(slug, slug, s.getName(), s.getDescription(), "LIBRARY", true,
                            missingTools(agent, SkillDefinitionType.allowedTools(s))))
                    .orElseGet(() -> new SkillViews.AgentSkillView(slug, slug, slug, null, "LIBRARY", false, List.of())));
        }
        return out;
    }

    private List<String> missingTools(AgentEntity agent, List<String> named) {
        Set<UUID> grantedIds = grants.findById_AgentId(agent.getId()).stream().map(g -> g.getId().getToolId()).collect(Collectors.toSet());
        Set<String> granted = tools.findAllById(grantedIds).stream().map(ToolEntity::getSlug).collect(Collectors.toSet());
        if (agent.isAllowHumanHandoff()) {
            granted.add("request_human_handoff");
        }
        return named.stream().filter(t -> !granted.contains(t)).toList();
    }

    // ------------------------------------------------------------------ validation

    /** Validates a request or parses a whole {@code document} (SKILL.md text); never throws for an invalid skill. */
    public SkillViews.ValidationResult validate(UUID environmentId, String document, SkillViews.SkillWriteRequest request) {
        requireEnvironment(environmentId);
        SkillViews.SkillWriteRequest skill = request;
        List<SkillViews.SkillIssue> issues = new ArrayList<>();
        if (document != null) {
            try {
                skill = fromDocument(document);
            } catch (IllegalArgumentException e) {
                issues.add(new SkillViews.SkillIssue("document", e.getMessage()));
                return new SkillViews.ValidationResult(false, issues, null);
            }
        }
        if (skill == null) {
            issues.add(new SkillViews.SkillIssue("", "send a skill or a SKILL.md document"));
            return new SkillViews.ValidationResult(false, issues, null);
        }
        issues.addAll(issues(skill, true));
        return new SkillViews.ValidationResult(issues.isEmpty(), issues, skill);
    }

    /** A SKILL.md text as a write request (slug derived from the name). */
    static SkillViews.SkillWriteRequest fromDocument(String document) {
        Map<String, Object> split = SkillMarkdown.split(document);
        @SuppressWarnings("unchecked")
        Map<String, Object> fm = (Map<String, Object>) split.get(SkillDefinitionKind.FRONTMATTER);
        String name = fm.get("name") == null ? null : String.valueOf(fm.get("name"));
        Map<String, Object> extra = new LinkedHashMap<>();
        fm.forEach((k, v) -> {
            if (!MODELED_KEYS.contains(k)) {
                extra.put(k, v);
            }
        });
        return new SkillViews.SkillWriteRequest(slugify(name), name,
                fm.get("description") == null ? null : String.valueOf(fm.get("description")),
                String.valueOf(split.get(SkillDefinitionKind.BODY)),
                SkillDefinitionKind.allowedTools(fm.get("allowed-tools")), extra, List.of());
    }

    static String slugify(String text) {
        String base = text == null ? "" : text.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return base.length() > 64 ? base.substring(0, 64).replaceAll("-+$", "") : base;
    }

    static List<SkillViews.SkillIssue> issues(SkillViews.SkillWriteRequest r, boolean checkSlug) {
        List<SkillViews.SkillIssue> out = new ArrayList<>();
        if (checkSlug && (r.slug() == null || !SLUG.matcher(r.slug()).matches())) {
            out.add(new SkillViews.SkillIssue("slug", "lower-case letters, digits and hyphens, at most 64 characters"));
        }
        if (r.name() == null || r.name().isBlank()) {
            out.add(new SkillViews.SkillIssue("name", "is required"));
        } else if (r.name().length() > MAX_NAME) {
            out.add(new SkillViews.SkillIssue("name", "is longer than " + MAX_NAME + " characters"));
        }
        if (r.description() == null || r.description().isBlank()) {
            out.add(new SkillViews.SkillIssue("description", "is required (it tells the model when to load the skill)"));
        } else if (r.description().length() > MAX_DESCRIPTION) {
            out.add(new SkillViews.SkillIssue("description", "is longer than " + MAX_DESCRIPTION + " characters"));
        }
        if (r.body() == null || r.body().isBlank()) {
            out.add(new SkillViews.SkillIssue("body", "is required"));
        } else if (r.body().length() > MAX_TEXT) {
            out.add(new SkillViews.SkillIssue("body", "is longer than " + MAX_TEXT + " characters"));
        }
        List<String> toolRefs = r.allowedTools() == null ? List.of() : r.allowedTools();
        for (int i = 0; i < toolRefs.size(); i++) {
            if (toolRefs.get(i) == null || !TOOL_REF.matcher(toolRefs.get(i)).matches()) {
                out.add(new SkillViews.SkillIssue("allowedTools[" + i + "]", "is not a tool slug"));
            }
        }
        if (r.frontmatter() != null) {
            r.frontmatter().keySet().stream().filter(MODELED_KEYS::contains).forEach(k ->
                    out.add(new SkillViews.SkillIssue("frontmatter." + k, "set '" + k + "' with its own field")));
        }
        List<SkillViews.SkillReference> refs = r.references() == null ? List.of() : r.references();
        if (refs.size() > MAX_REFERENCES) {
            out.add(new SkillViews.SkillIssue("references", "at most " + MAX_REFERENCES + " references"));
        }
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < refs.size(); i++) {
            SkillViews.SkillReference ref = refs.get(i);
            if (ref == null || !SkillDefinitionKind.validReferenceName(ref.name())) {
                out.add(new SkillViews.SkillIssue("references[" + i + "].name", "a file name ending in .md (letters, digits, . _ -)"));
            } else if (!names.add(ref.name())) {
                out.add(new SkillViews.SkillIssue("references[" + i + "].name", "'" + ref.name() + "' is listed twice"));
            }
            if (ref != null && ref.content() != null && ref.content().length() > MAX_TEXT) {
                out.add(new SkillViews.SkillIssue("references[" + i + "].content", "is longer than " + MAX_TEXT + " characters"));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ writes

    @Transactional
    public Created create(UUID environmentId, SkillViews.SkillWriteRequest request, String actor) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        ProjectEntity project = requireProject(environment);
        List<SkillViews.SkillIssue> issues = issues(request, true);
        if (!issues.isEmpty()) {
            throw new SkillInvalidException(issues);
        }
        if (skills.findByEnvironmentIdAndSlug(environmentId, request.slug()).isPresent()) {
            throw new FieldConflictException("slug", "A skill with slug '" + request.slug() + "' already exists in this environment");
        }
        Instant now = Instant.now();
        SkillEntity row = SkillEntity.builder().environmentId(environmentId).slug(request.slug()).updatedAt(now).build();
        skillType.applyParsed(row, parsed(UUID.randomUUID().toString(), request.slug(), request));
        row.setSyncStatus(SyncStatus.DIRTY);
        SkillEntity saved = skills.save(row);
        ParsedSkill document = parsed(saved.getId().toString(), saved.getSlug(), request);
        ChangeProposalResult result;
        try {
            result = write(environment, project, document, Set.of(), null, "Create skill " + saved.getSlug() + " via platform UI",
                    actor, saved.getId(), null);
        } catch (RuntimeException e) {
            skills.deleteById(saved.getId());
            throw e;
        }
        switch (result) {
            case ChangeProposalResult.DirectCommit direct -> {
                saved.setSourceCommitSha(direct.newCommitSha());
                saved.setSourceBlobSha(direct.newBlobSha());
                saved.setSyncStatus(SyncStatus.CLEAN);
                skills.save(saved);
            }
            case ChangeProposalResult.PullRequest pr -> {
                saved.setPendingPrUrl(pr.prUrl());
                skills.save(saved);
            }
            case ChangeProposalResult.StaleBase stale -> skills.deleteById(saved.getId());
        }
        return new Created(saved.getId(), result);
    }

    @Transactional
    public ChangeProposalResult change(UUID environmentId, UUID skillId, SkillViews.SkillWriteRequest request, String baseBlobSha,
                                       String actor) {
        SkillEntity skill = require(environmentId, skillId);
        EnvironmentEntity environment = requireEnvironment(environmentId);
        ProjectEntity project = requireProject(environment);
        if (request.slug() != null && !request.slug().isBlank() && !request.slug().equals(skill.getSlug())) {
            throw new InvalidFieldException("slug", "A skill's slug can't be changed (create a new skill instead)");
        }
        request = keepOmittedParts(request, skill);
        List<SkillViews.SkillIssue> issues = issues(request, false);
        if (!issues.isEmpty()) {
            throw new SkillInvalidException(issues);
        }
        JsonNode before = after(skill);
        ParsedSkill document = parsed(skill.getId().toString(), skill.getSlug(), request);
        Set<String> removedReferences = new LinkedHashSet<>(SkillDefinitionType.references(skill).keySet());
        removedReferences.removeAll(document.references().keySet());
        ChangeProposalResult result = write(environment, project, document, removedReferences, baseBlobSha,
                "Update skill " + skill.getSlug() + " via platform UI", actor, skill.getId(), before);
        if (result instanceof ChangeProposalResult.DirectCommit direct) {
            skillType.applyParsed(skill, document);
            skill.setSourceCommitSha(direct.newCommitSha());
            skill.setSourceBlobSha(direct.newBlobSha());
            skill.setSyncStatus(SyncStatus.CLEAN);
            skill.setPendingPrUrl(null);
            skill.setUpdatedAt(Instant.now());
            skills.save(skill);
        } else if (result instanceof ChangeProposalResult.PullRequest pr) {
            // Audit #5: the served skill keeps its content until the pull request merges.
            skill.setSyncStatus(SyncStatus.DIRTY);
            skill.setPendingPrUrl(pr.prUrl());
            skills.save(skill);
        }
        return result;
    }

    @Transactional
    public ChangeProposalResult delete(UUID environmentId, UUID skillId, String actor) {
        SkillEntity skill = require(environmentId, skillId);
        EnvironmentEntity environment = requireEnvironment(environmentId);
        ProjectEntity project = requireProject(environment);
        JsonNode before = after(skill);
        Set<String> paths = new LinkedHashSet<>();
        SkillDefinitionType.references(skill).keySet().forEach(name ->
                paths.add(DefinitionKinds.SKILL.directory() + "/" + skill.getSlug() + "/" + SkillDefinitionKind.REFERENCES_DIR + name));
        paths.add(skill.getFilePath());
        UUID correlationId = UUID.randomUUID();
        GitWriteService.WriteResult written = gitWriteService.proposeFiles(new GitWriteService.FilesChangeCommand(
                target(environment, project, skill.getFilePath()), Map.of(), paths, skill.getSourceBlobSha(),
                GitRefs.protectedWrites(project, environment), "Delete skill " + skill.getSlug() + " via platform UI", correlationId));
        return switch (written) {
            case GitWriteService.DirectCommitResult direct -> {
                record(actor, "skill.deleted", skillId, before, null, direct.newCommitSha(), project, environmentId);
                skills.deleteById(skillId);
                yield new ChangeProposalResult.DirectCommit(direct.newCommitSha(), null);
            }
            case GitWriteService.PullRequestResult pr -> {
                record(actor, "skill.delete.proposed_pr", skillId, before, objectMapper.valueToTree(Map.of("prUrl", pr.prUrl())),
                        null, project, environmentId);
                skill.setSyncStatus(SyncStatus.DIRTY);
                skill.setPendingPrUrl(pr.prUrl());
                skills.save(skill);
                yield new ChangeProposalResult.PullRequest(pr.prNumber(), pr.prUrl(), pr.branchName());
            }
            case GitWriteService.StaleBaseResult stale -> {
                conflicts.notifyConflict(new ConflictNotification(environmentId, "skill", skillId, ConflictKind.STALE_BASE,
                        skill.getSourceBlobSha(), null, stale.currentBlobSha()));
                yield new ChangeProposalResult.StaleBase(stale.currentBlobSha(), stale.yourBaseSha());
            }
        };
    }

    /** Writes SKILL.md + references (and removes {@code removedReferences}) through {@link GitWriteService#proposeFiles}. */
    private ChangeProposalResult write(EnvironmentEntity environment, ProjectEntity project, ParsedSkill document,
                                       Set<String> removedReferences, String baseBlobSha, String message, String actor,
                                       UUID skillId, JsonNode before) {
        Map<String, String> files = serializer.toFiles(document);
        Set<String> deletes = removedReferences.stream()
                .map(name -> DefinitionKinds.SKILL.directory() + "/" + document.slug() + "/" + SkillDefinitionKind.REFERENCES_DIR + name)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        UUID correlationId = UUID.randomUUID();
        GitWriteService.WriteResult written = gitWriteService.proposeFiles(new GitWriteService.FilesChangeCommand(
                target(environment, project, document.filePath()), files, deletes, baseBlobSha, GitRefs.protectedWrites(project, environment),
                message, correlationId));
        return switch (written) {
            case GitWriteService.DirectCommitResult direct -> {
                record(actor, "skill.change.committed", skillId, before, objectMapper.valueToTree(Map.of("files", files.keySet())),
                        direct.newCommitSha(), project, environment.getId());
                yield new ChangeProposalResult.DirectCommit(direct.newCommitSha(), direct.newBlobSha());
            }
            case GitWriteService.PullRequestResult pr -> {
                record(actor, "skill.change.proposed_pr", skillId, before,
                        objectMapper.valueToTree(Map.of("files", files.keySet(), "prUrl", pr.prUrl())), null, project, environment.getId());
                yield new ChangeProposalResult.PullRequest(pr.prNumber(), pr.prUrl(), pr.branchName());
            }
            case GitWriteService.StaleBaseResult stale -> {
                conflicts.notifyConflict(new ConflictNotification(environment.getId(), "skill", skillId, ConflictKind.STALE_BASE,
                        baseBlobSha, null, stale.currentBlobSha()));
                yield new ChangeProposalResult.StaleBase(stale.currentBlobSha(), stale.yourBaseSha());
            }
        };
    }

    /**
     * A change that omits {@code allowedTools}, {@code frontmatter} or {@code references} keeps the
     * stored ones, like every
     * other definition's change ("omitted keeps"). Treating an omitted list as empty silently dropped
     * the extra frontmatter keys and deleted every reference file in the same commit. An explicit
     * {@code {}} / {@code []} still clears them.
     */
    private SkillViews.SkillWriteRequest keepOmittedParts(SkillViews.SkillWriteRequest request, SkillEntity skill) {
        if (request.allowedTools() != null && request.frontmatter() != null && request.references() != null) {
            return request;
        }
        List<String> allowedTools = request.allowedTools() != null ? request.allowedTools()
                : SkillDefinitionType.allowedTools(skill);
        Map<String, Object> frontmatter = request.frontmatter() != null ? request.frontmatter() : skillType.frontmatter(skill);
        List<SkillViews.SkillReference> references = request.references() != null ? request.references()
                : SkillDefinitionType.references(skill).entrySet().stream()
                        .map(e -> new SkillViews.SkillReference(e.getKey(), e.getValue()))
                        .toList();
        return new SkillViews.SkillWriteRequest(request.slug(), request.name(), request.description(), request.body(),
                allowedTools, frontmatter, references);
    }

    private static GitRef target(EnvironmentEntity environment, ProjectEntity project, String path) {
        return GitRefs.of(project, environment, path);
    }

    private static ParsedSkill parsed(String id, String slug, SkillViews.SkillWriteRequest r) {
        Map<String, String> references = new TreeMap<>();
        if (r.references() != null) {
            r.references().forEach(ref -> references.put(ref.name(), ref.content() == null ? "" : ref.content()));
        }
        List<String> tools = r.allowedTools() == null ? List.of()
                : r.allowedTools().stream().map(String::trim).distinct().toList();
        return new ParsedSkill(id, DefinitionKinds.SKILL.filePath(slug), null, slug, r.name().trim(), r.description().trim(),
                tools, r.frontmatter() == null ? Map.of() : r.frontmatter(), r.body(), references);
    }

    private void record(String actor, String action, UUID skillId, JsonNode before, JsonNode after, String commitSha,
                        ProjectEntity project, UUID environmentId) {
        // audit_log.organization_id is NOT NULL: resolved from the environment's project.
        audit.record(ActorType.USER, actor, action, "skill", skillId, before, after, commitSha, UUID.randomUUID(),
                project.getOrganizationId(), project.getId(), environmentId);
    }

    private JsonNode after(SkillEntity skill) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("slug", skill.getSlug());
        m.put("name", skill.getName());
        m.put("allowedTools", SkillDefinitionType.allowedTools(skill));
        m.put("references", SkillDefinitionType.references(skill).keySet());
        return objectMapper.valueToTree(m);
    }

    // ------------------------------------------------------------------ helpers

    private SkillEntity require(UUID environmentId, UUID skillId) {
        return skills.findById(skillId).filter(s -> s.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Skill not found: " + skillId));
    }

    private EnvironmentEntity requireEnvironment(UUID environmentId) {
        return environments.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
    }

    private ProjectEntity requireProject(EnvironmentEntity environment) {
        return projects.findById(environment.getProjectId())
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + environment.getProjectId()));
    }

    private SkillViews.SkillSummary summary(SkillEntity s) {
        return new SkillViews.SkillSummary(s.getId(), s.getEnvironmentId(), s.getSlug(), s.getName(), s.getDescription(),
                SkillDefinitionType.allowedTools(s), List.copyOf(SkillDefinitionType.references(s).keySet()), s.getFilePath(),
                s.getSourceCommitSha(), s.getSourceBlobSha(), s.getSyncStatus() == null ? null : s.getSyncStatus().name(),
                s.getPendingPrUrl(), s.getUpdatedAt());
    }

    private SkillViews.SkillDetail detail(SkillEntity s) {
        List<SkillViews.SkillReference> refs = new ArrayList<>();
        SkillDefinitionType.references(s).forEach((name, content) -> refs.add(new SkillViews.SkillReference(name, content)));
        return new SkillViews.SkillDetail(s.getId(), s.getEnvironmentId(), s.getSlug(), s.getName(), s.getDescription(),
                SkillDefinitionType.allowedTools(s), List.copyOf(SkillDefinitionType.references(s).keySet()), s.getFilePath(),
                s.getSourceCommitSha(), s.getSourceBlobSha(), s.getSyncStatus() == null ? null : s.getSyncStatus().name(),
                s.getPendingPrUrl(), s.getUpdatedAt(), s.getBody(), skillType.frontmatter(s), refs);
    }
}
