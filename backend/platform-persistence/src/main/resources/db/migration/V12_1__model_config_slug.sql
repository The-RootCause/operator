-- Portable model config references (audit #3): a slug unique per project, so git-tracked
-- definitions (agent.yaml `model:`, kb.yaml `embedding_model:`, function `modelConfig`, kb.yaml
-- retrieval `llm_rerank_model:`) name a model config the same way in every environment and on
-- every instance, instead of by its row id. Ids are still accepted when reading (back compat).

ALTER TABLE model_configs ADD COLUMN slug varchar(120);

-- Backfill from the model name: lower-case, non-alphanumerics → '-', trimmed; duplicates inside a
-- project get a short id suffix (deterministic, and cannot collide with another backfilled slug).
WITH base AS (
    SELECT id,
           project_id,
           COALESCE(NULLIF(trim(BOTH '-' FROM regexp_replace(lower(model_name), '[^a-z0-9]+', '-', 'g')), ''), 'model') AS s
    FROM model_configs
), numbered AS (
    SELECT id, s, row_number() OVER (PARTITION BY project_id, s ORDER BY id) AS n
    FROM base
)
UPDATE model_configs m
SET slug = left(CASE WHEN numbered.n = 1 THEN numbered.s ELSE numbered.s || '-' || left(m.id::text, 8) END, 120)
FROM numbered
WHERE numbered.id = m.id;

ALTER TABLE model_configs ALTER COLUMN slug SET NOT NULL;

-- A row inserted without a slug (raw SQL, seed scripts) gets one derived from its model name plus
-- an id prefix; the application sets a nicer, project-unique one itself (ModelConfigRefs).
CREATE FUNCTION model_configs_default_slug() RETURNS trigger AS $$
BEGIN
    IF NEW.slug IS NULL OR NEW.slug = '' THEN
        NEW.slug := left(
            COALESCE(NULLIF(trim(BOTH '-' FROM regexp_replace(lower(COALESCE(NEW.model_name, '')), '[^a-z0-9]+', '-', 'g')), ''), 'model')
                || '-' || left(COALESCE(NEW.id::text, md5(random()::text)), 8),
            120);
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER model_configs_default_slug
    BEFORE INSERT ON model_configs
    FOR EACH ROW EXECUTE FUNCTION model_configs_default_slug();

-- Platform-wide configs (project_id NULL) share one namespace.
CREATE UNIQUE INDEX uq_model_configs_project_slug
    ON model_configs (COALESCE(project_id, '00000000-0000-0000-0000-000000000000'::uuid), slug);
