package com.platform.application.gitwrite;

import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ToolRepository;

import java.util.function.Consumer;

/**
 * The write-path bookkeeping of one definition's index row (agents, tools, knowledge bases,
 * functions share the columns but no supertype): the sync status, the pending pull request marker,
 * the commit/blob anchor, and how to save or delete the row. {@link DefinitionWriteService} settles a
 * write outcome on it; the per-type writers build one per call.
 */
record DefinitionRow(
        Consumer<SyncStatus> syncStatus,
        Consumer<String> pendingPrUrl,
        Consumer<String> sourceCommitSha,
        Consumer<String> sourceBlobSha,
        Runnable save,
        Runnable delete) {

    static DefinitionRow of(AgentEntity agent, AgentRepository repository) {
        return new DefinitionRow(agent::setSyncStatus, agent::setPendingPrUrl, agent::setSourceCommitSha,
                agent::setSourceBlobSha, () -> repository.save(agent), () -> repository.deleteById(agent.getId()));
    }

    static DefinitionRow of(ToolEntity tool, ToolRepository repository) {
        return new DefinitionRow(tool::setSyncStatus, tool::setPendingPrUrl, tool::setSourceCommitSha,
                tool::setSourceBlobSha, () -> repository.save(tool), () -> repository.deleteById(tool.getId()));
    }

    static DefinitionRow of(KnowledgeBaseEntity kb, KnowledgeBaseRepository repository) {
        return new DefinitionRow(kb::setSyncStatus, kb::setPendingPrUrl, kb::setSourceCommitSha,
                kb::setSourceBlobSha, () -> repository.save(kb), () -> repository.deleteById(kb.getId()));
    }

    static DefinitionRow of(FunctionEntity function, FunctionRepository repository) {
        return new DefinitionRow(function::setSyncStatus, function::setPendingPrUrl, function::setSourceCommitSha,
                function::setSourceBlobSha, () -> repository.save(function), () -> repository.deleteById(function.getId()));
    }

    /** The same row with another save/delete (e.g. a delete that also removes vectors). */
    DefinitionRow withSave(Runnable newSave) {
        return new DefinitionRow(syncStatus, pendingPrUrl, sourceCommitSha, sourceBlobSha, newSave, delete);
    }

    DefinitionRow withDelete(Runnable newDelete) {
        return new DefinitionRow(syncStatus, pendingPrUrl, sourceCommitSha, sourceBlobSha, save, newDelete);
    }

    /**
     * Audit #5: the marker a proposed (not yet merged) change leaves on the served row — DIRTY plus
     * the PR url. Never the proposed content itself.
     */
    void markPending(String prUrl) {
        syncStatus.accept(SyncStatus.DIRTY);
        pendingPrUrl.accept(prUrl);
    }

    /** Live on the branch: anchors the stale-base check to the new commit/blob sha and marks the row CLEAN. */
    void anchor(ChangeProposalResult.DirectCommit direct) {
        sourceCommitSha.accept(direct.newCommitSha());
        sourceBlobSha.accept(direct.newBlobSha());
        syncStatus.accept(SyncStatus.CLEAN);
    }
}
