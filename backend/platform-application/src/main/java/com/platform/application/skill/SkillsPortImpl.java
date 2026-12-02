package com.platform.application.skill;

import com.platform.application.definition.SkillDefinitionType;
import com.platform.langchain4j.skills.SkillsPort;
import com.platform.persistence.jpa.entity.ConversationLoadedSkillEntity;
import com.platform.persistence.jpa.entity.SkillEntity;
import com.platform.persistence.jpa.repository.ConversationLoadedSkillRepository;
import com.platform.persistence.jpa.repository.SkillRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** {@link SkillsPort} over the {@code skills} index and {@code conversation_loaded_skills} (V12_4). */
@Component
public class SkillsPortImpl implements SkillsPort {

    private static final Logger log = LoggerFactory.getLogger(SkillsPortImpl.class);

    private final SkillRepository skills;
    private final ConversationLoadedSkillRepository loadedSkills;

    public SkillsPortImpl(SkillRepository skills, ConversationLoadedSkillRepository loadedSkills) {
        this.skills = skills;
        this.loadedSkills = loadedSkills;
    }

    @Override
    public List<ResolvedSkill> resolve(UUID environmentId, List<String> slugs) {
        List<ResolvedSkill> out = new ArrayList<>();
        for (String slug : slugs) {
            skills.findByEnvironmentIdAndSlug(environmentId, slug).ifPresent(s -> out.add(toResolved(s)));
        }
        return out;
    }

    static ResolvedSkill toResolved(SkillEntity s) {
        // The model activates a library skill by its slug (unique in the environment).
        return new ResolvedSkill(s.getSlug(), s.getDescription(), s.getBody(), SkillDefinitionType.references(s),
                SkillDefinitionType.allowedTools(s));
    }

    @Override
    public Set<String> loadedSkills(UUID conversationId) {
        Set<String> out = new LinkedHashSet<>();
        if (conversationId != null) {
            loadedSkills.findById_ConversationIdOrderByLoadedAtAsc(conversationId).forEach(r -> out.add(r.getId().getSkillName()));
        }
        return out;
    }

    @Override
    public void markLoaded(UUID conversationId, String skillName) {
        if (conversationId == null || skillName == null || skillName.isBlank()) {
            return;
        }
        try {
            var key = new ConversationLoadedSkillEntity.Key(conversationId, skillName);
            if (!loadedSkills.existsById(key)) {
                loadedSkills.save(new ConversationLoadedSkillEntity(key, Instant.now()));
            }
        } catch (RuntimeException e) {
            // Best effort: the activation already happened this turn; only re-attachment next turn is lost.
            log.warn("Could not record skill {} as loaded for conversation {}: {}", skillName, conversationId, e.getMessage());
        }
    }
}
