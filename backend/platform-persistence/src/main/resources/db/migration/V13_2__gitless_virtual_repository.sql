-- Gitless projects as a virtual repository (docs/gitless.md): every environment of a project
-- without a git host holds its definition files here, exactly the files a git branch would hold
-- (agents/<slug>/agent.yaml, …, variables.yaml). The definition tables stay the queryable index,
-- synced from these documents the same way a git branch is synced; fork, diff, merge and version
-- tokens work on the documents (the canonical YAML model git uses).
CREATE TABLE environment_documents (
    environment_id UUID        NOT NULL REFERENCES environments (id) ON DELETE CASCADE,
    path           TEXT        NOT NULL,
    content        TEXT        NOT NULL,
    -- git blob sha-1 of content ("blob <len>\0<content>"), the same compare-and-swap token git uses
    blob_sha       TEXT        NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (environment_id, path)
);
CREATE INDEX environment_documents_blob_sha_idx ON environment_documents (blob_sha);

-- The merge base of a fork pair, per definition (its primary file path): the canonical document
-- both environments last agreed on (taken at fork time, advanced by every merge) — the gitless
-- counterpart of git's merge-base commit.
CREATE TABLE environment_merge_bases (
    child_environment_id  UUID        NOT NULL REFERENCES environments (id) ON DELETE CASCADE,
    parent_environment_id UUID        NOT NULL REFERENCES environments (id) ON DELETE CASCADE,
    path                  TEXT        NOT NULL,
    content               JSONB       NOT NULL,
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (child_environment_id, parent_environment_id, path)
);
CREATE INDEX environment_merge_bases_parent_idx ON environment_merge_bases (parent_environment_id);

-- Data migration: existing gitless environments get their documents rendered from the current
-- rows, and existing environment_fork_snapshots rows (the former per-entity merge bases) are
-- converted into environment_merge_bases, by GitlessRepositoryBackfill at application start
-- (rendering needs the definition serializers, which are Java). Converted snapshot rows are
-- deleted; the environment_fork_snapshots table itself is no longer written.
