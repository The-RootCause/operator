-- Environment-level declarations in git (variables.yaml): an environment variable's schema now
-- carries a type hint and a description next to its key and secret flag. Values stay here only.
ALTER TABLE environment_variables ADD COLUMN type TEXT NOT NULL DEFAULT 'string';
ALTER TABLE environment_variables ADD COLUMN description TEXT;
