-- Fork lineage (R3-1): which environment an environment was forked from, exposed on the
-- environment summary as `forkedFromEnvironmentId`, so the UI only asks for merge previews between
-- pairs that can actually merge (a gitless merge needs a direct fork relationship; asking for any
-- other pair 400s). Set at creation for both gitless and git-backed forks. NULL = not forked
-- (the default environment, a plain "new environment", or one whose parent was deleted —
-- ON DELETE SET NULL, R3-11).
ALTER TABLE environments
    ADD COLUMN forked_from_environment_id uuid REFERENCES environments(id) ON DELETE SET NULL;

CREATE INDEX idx_environments_forked_from ON environments(forked_from_environment_id);

-- Backfill existing gitless forks from their fork-time snapshots: the snapshot rows of a fork
-- point at the environment it was copied from (a merge only ever adds rows for the same pair).
UPDATE environments e
SET forked_from_environment_id = s.source_environment_id
FROM (
    SELECT DISTINCT ON (environment_id) environment_id, source_environment_id
    FROM environment_fork_snapshots
    ORDER BY environment_id, created_at
) s
WHERE s.environment_id = e.id
  AND s.source_environment_id <> e.id
  AND e.forked_from_environment_id IS NULL;
