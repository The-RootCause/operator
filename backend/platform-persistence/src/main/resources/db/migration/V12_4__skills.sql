-- Skills (docs/skills.md): the queryable runtime index of skills/<slug>/SKILL.md (+ references/*.md)
-- in an environment's repository. Like every git-tracked definition, the repository (or, gitless,
-- this table with fork snapshots) is the source of truth; agents reference skills by slug in
-- runtime.skills.

CREATE TABLE skills (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    environment_id    uuid         NOT NULL REFERENCES environments(id) ON DELETE CASCADE,
    slug              varchar(120) NOT NULL,
    file_path         text         NOT NULL,
    name              varchar(120) NOT NULL,
    description       text         NOT NULL,
    -- tool slugs from the frontmatter's allowed-tools, in order
    allowed_tools     jsonb        NOT NULL DEFAULT '[]'::jsonb,
    -- every other frontmatter key, as written
    frontmatter       jsonb        NOT NULL DEFAULT '{}'::jsonb,
    body              text         NOT NULL DEFAULT '',
    -- reference file name -> content (references/<name>.md)
    reference_files   jsonb        NOT NULL DEFAULT '{}'::jsonb,
    source_commit_sha varchar(64),
    source_blob_sha   varchar(80),
    sync_status       varchar(20)  NOT NULL DEFAULT 'CLEAN',
    pending_pr_url    varchar(1024),
    updated_at        timestamptz  NOT NULL DEFAULT now(),
    UNIQUE (environment_id, slug)
);

CREATE INDEX idx_skills_environment_id ON skills (environment_id);

-- Skills a conversation has activated (activate_skill), so later turns re-attach their
-- instructions: chat memory keeps only user/assistant text, not the activation's tool result.
CREATE TABLE conversation_loaded_skills (
    conversation_id uuid         NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    skill_name      varchar(120) NOT NULL,
    loaded_at       timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (conversation_id, skill_name)
);
