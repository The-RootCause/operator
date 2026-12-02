package com.platform.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "agent_subagent_edges")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentSubagentEdgeEntity {

    @EmbeddedId
    private AgentSubagentEdgeId id;

    @Column(name = "can_delegate", nullable = false)
    private boolean canDelegate;

    @Column(name = "can_read_output", nullable = false)
    private boolean canReadOutput;

    @Column(name = "is_visible", nullable = false)
    private boolean isVisible;

    @Column(name = "entry_condition")
    private String entryCondition;

    @Column(name = "exit_condition")
    private String exitCondition;

    /** {@code DELEGATE} (default) or {@code TRANSFER}; see {@code com.platform.domain.SubagentEdgeMode}. */
    @Builder.Default
    @Column(name = "mode", nullable = false, length = 16)
    private String mode = "DELEGATE";

    /** Pre-routing constructor (mode {@code DELEGATE}), kept for existing callers. */
    public AgentSubagentEdgeEntity(AgentSubagentEdgeId id, boolean canDelegate, boolean canReadOutput, boolean isVisible,
                                   String entryCondition, String exitCondition) {
        this(id, canDelegate, canReadOutput, isVisible, entryCondition, exitCondition, "DELEGATE");
    }
}
