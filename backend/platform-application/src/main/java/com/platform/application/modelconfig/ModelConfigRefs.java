package com.platform.application.modelconfig;

import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Portable model config references (audit #3). Git-tracked definitions name a model config by
 * its <b>slug</b> (unique per project, {@code model_configs.slug}) — agent.yaml {@code model:},
 * kb.yaml {@code embedding_model:} and {@code retrieval.llm_rerank_model:}, a function step's
 * {@code modelConfig} — so the same file means the same thing in every environment and on every
 * instance. Reading accepts a slug or, for files written before slugs existed, a row id.
 * The database keeps ids; this class converts at the git boundary.
 */
@Component
public class ModelConfigRefs {

    public static final Pattern SLUG = Pattern.compile("^[a-z0-9]([a-z0-9-]{0,118}[a-z0-9])?$");

    private final ModelConfigRepository repository;

    public ModelConfigRefs(ModelConfigRepository repository) {
        this.repository = repository;
    }

    /** A model config usable in {@code projectId} (its own or platform-wide) by slug or id. */
    public Optional<ModelConfigEntity> resolve(UUID projectId, String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        String trimmed = ref.trim();
        UUID id = uuidOrNull(trimmed);
        if (id != null) {
            return repository.findById(id).filter(mc -> mc.getProjectId() == null || Objects.equals(mc.getProjectId(), projectId));
        }
        Optional<ModelConfigEntity> own = projectId == null ? Optional.empty() : repository.findByProjectIdAndSlug(projectId, trimmed);
        return own.isPresent() ? own : repository.findByProjectIdIsNullAndSlug(trimmed);
    }

    public Optional<UUID> resolveId(UUID projectId, String ref) {
        return resolve(projectId, ref).map(ModelConfigEntity::getId);
    }

    /** The reference to write into a git-tracked file for a stored id: its slug (or the id when unknown). */
    public String refFor(UUID modelConfigId) {
        if (modelConfigId == null) {
            return null;
        }
        return repository.findById(modelConfigId).map(ModelConfigEntity::getSlug)
                .filter(s -> !s.isBlank()).orElse(modelConfigId.toString());
    }

    /** Same, for a reference that may already be a slug or an id string. */
    public String refFor(String ref) {
        UUID id = uuidOrNull(ref);
        return id == null ? ref : refFor(id);
    }

    /**
     * A slug unique in {@code projectId}, from {@code desired} (slugified); {@code -2}, {@code -3}…
     * when taken by another config than {@code selfId}.
     */
    public String uniqueSlug(UUID projectId, String desired, UUID selfId) {
        String base = slugify(desired);
        String candidate = base;
        for (int n = 2; isTaken(projectId, candidate, selfId); n++) {
            String suffix = "-" + n;
            candidate = base.substring(0, Math.min(base.length(), 120 - suffix.length())) + suffix;
        }
        return candidate;
    }

    /** Validates a user-chosen slug (400 on {@code slug}) and that it is free in the project. */
    public String requireAvailable(UUID projectId, String slug, UUID selfId) {
        String s = slug == null ? "" : slug.trim();
        if (!SLUG.matcher(s).matches()) {
            throw new InvalidFieldException("slug",
                    "Use lower-case letters, digits and hyphens (1–120 characters, no leading/trailing hyphen).");
        }
        if (isTaken(projectId, s, selfId)) {
            throw new FieldConflictException("slug",
                    "Another model config in this project already uses the slug '" + s + "'.");
        }
        return s;
    }

    private boolean isTaken(UUID projectId, String slug, UUID selfId) {
        Optional<ModelConfigEntity> existing = projectId == null
                ? repository.findByProjectIdIsNullAndSlug(slug)
                : repository.findByProjectIdAndSlug(projectId, slug);
        return existing.filter(mc -> !mc.getId().equals(selfId)).isPresent();
    }

    public static String slugify(String text) {
        String base = text == null ? "" : text.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (base.isEmpty()) {
            base = "model";
        }
        return base.length() > 110 ? base.substring(0, 110).replaceAll("-+$", "") : base;
    }

    static UUID uuidOrNull(String s) {
        if (s == null) {
            return null;
        }
        try {
            return UUID.fromString(s.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
