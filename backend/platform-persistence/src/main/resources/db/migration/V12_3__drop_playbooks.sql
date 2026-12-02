-- Playbooks were a dead surface (no UI, never forked or merged, no runtime caller) superseded by
-- Functions (docs/functions.md). The definition registry (DefinitionKinds / DefinitionType) has no
-- playbook type, so a playbooks/<slug>/playbook.yaml file in a repository is simply not tracked.
DROP TABLE IF EXISTS playbooks;
