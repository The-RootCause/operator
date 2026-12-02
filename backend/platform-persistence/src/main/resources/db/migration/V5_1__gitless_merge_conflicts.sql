-- Gitless merge conflicts (RT-11): a gitless (Postgres-only) merge that stops on a CONFLICT now
-- persists one sync_conflicts row per conflicting entity, so the existing
-- GET /environments/{envId}/conflicts + POST /conflicts/{id}/resolve endpoints can list and resolve
-- it. kind = 'GITLESS_MERGE_CONFLICT'; environment_id = the merge SOURCE environment (the one whose
-- merge page lists it), target_environment_id = the merge target. base_sha / ours_sha / theirs_sha
-- hold canonical content hashes of base / source / target (the conflict's fingerprint: a stored
-- resolution only applies while all three are unchanged). details carries the per-field
-- base/source/target values and, once resolved, the chosen resolution.
ALTER TABLE sync_conflicts
    ADD COLUMN target_environment_id uuid REFERENCES environments(id) ON DELETE CASCADE,
    ADD COLUMN details               jsonb;

CREATE INDEX idx_sync_conflicts_environment_target ON sync_conflicts(environment_id, target_environment_id);
