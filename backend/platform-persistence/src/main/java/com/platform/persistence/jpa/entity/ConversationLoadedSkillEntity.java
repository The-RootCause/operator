package com.platform.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/** A skill a conversation activated (V12_4): later turns re-attach its instructions. */
@Entity
@Table(name = "conversation_loaded_skills")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ConversationLoadedSkillEntity {

    @EmbeddedId
    private Key id;

    @Column(name = "loaded_at", nullable = false)
    private Instant loadedAt;

    @Embeddable
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {

        @Column(name = "conversation_id", nullable = false)
        private UUID conversationId;

        @Column(name = "skill_name", nullable = false)
        private String skillName;
    }
}
