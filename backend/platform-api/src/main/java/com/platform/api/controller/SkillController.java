package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.skill.SkillService;
import com.platform.application.skill.SkillViews;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The environment's skills library (docs/skills.md): {@code skills/<slug>/SKILL.md} +
 * {@code references/*.md}. Writes answer like every git-tracked definition: 200/201 direct commit or
 * gitless, 202 + {@code Location} pull request, 409 {@code STALE_BASE}; an invalid skill is a 400
 * {@code INVALID_SKILL} with every issue. The slug is immutable.
 */
@RestController
public class SkillController {

    private final SkillService skills;

    public SkillController(SkillService skills) {
        this.skills = skills;
    }

    @GetMapping("/api/v1/environments/{envId}/skills")
    public List<SkillViews.SkillSummary> list(@PathVariable UUID envId) {
        return skills.list(envId);
    }

    @GetMapping("/api/v1/environments/{envId}/skills/{skillId}")
    public SkillViews.SkillDetail get(@PathVariable UUID envId, @PathVariable UUID skillId) {
        return skills.get(envId, skillId);
    }

    @PostMapping("/api/v1/environments/{envId}/skills")
    public ResponseEntity<Map<String, Object>> create(@PathVariable UUID envId, @RequestBody SkillViews.SkillWriteRequest request,
                                                      Authentication authentication) {
        SkillService.Created created = skills.create(envId, request, AuthenticatedPrincipals.principalId(authentication));
        return ChangeProposalResponses.toCreateResponseEntity(
                new GitChangeProposalService.NewEntityResult(created.id(), created.change()));
    }

    /** {@link SkillViews.SkillWriteRequest} plus the loaded {@code sourceBlobSha} as {@code baseCommitSha}. */
    public record SkillChangeRequest(String slug, String name, String description, String body, List<String> allowedTools,
                                     Map<String, Object> frontmatter, List<SkillViews.SkillReference> references,
                                     String baseCommitSha) {
    }

    @PutMapping("/api/v1/environments/{envId}/skills/{skillId}/changes")
    public ResponseEntity<Map<String, Object>> change(@PathVariable UUID envId, @PathVariable UUID skillId,
                                                      @RequestBody SkillChangeRequest request, Authentication authentication) {
        return ChangeProposalResponses.toResponseEntity(skills.change(envId, skillId,
                new SkillViews.SkillWriteRequest(request.slug(), request.name(), request.description(), request.body(),
                        request.allowedTools(), request.frontmatter(), request.references()),
                request.baseCommitSha(), AuthenticatedPrincipals.principalId(authentication)));
    }

    @DeleteMapping("/api/v1/environments/{envId}/skills/{skillId}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable UUID envId, @PathVariable UUID skillId,
                                                      Authentication authentication) {
        return ChangeProposalResponses.toResponseEntity(
                skills.delete(envId, skillId, AuthenticatedPrincipals.principalId(authentication)));
    }

    /** Either {@code document} (a whole SKILL.md) or the skill's fields. */
    public record SkillValidateRequest(String document, String slug, String name, String description, String body,
                                       List<String> allowedTools, Map<String, Object> frontmatter,
                                       List<SkillViews.SkillReference> references) {
    }

    @Operation(summary = "Validate a skill or parse a SKILL.md",
            description = "Never 400s for an invalid skill: {valid, errors, skill} — skill is the parsed/normalized form.")
    @PostMapping("/api/v1/environments/{envId}/skills/validate")
    public SkillViews.ValidationResult validate(@PathVariable UUID envId, @RequestBody SkillValidateRequest request) {
        SkillViews.SkillWriteRequest fields = request.document() != null ? null
                : new SkillViews.SkillWriteRequest(request.slug(), request.name(), request.description(), request.body(),
                        request.allowedTools(), request.frontmatter(), request.references());
        return skills.validate(envId, request.document(), fields);
    }

    @GetMapping("/api/v1/environments/{envId}/skills/{skillId}/tool-gaps")
    public List<SkillViews.ToolGap> toolGaps(@PathVariable UUID envId, @PathVariable UUID skillId) {
        return skills.toolGaps(envId, skillId);
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/skills")
    public List<SkillViews.AgentSkillView> agentSkills(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return skills.agentSkills(envId, agentId);
    }
}
