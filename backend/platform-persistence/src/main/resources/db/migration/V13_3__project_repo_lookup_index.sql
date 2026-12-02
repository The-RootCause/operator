-- Push webhooks (every provider), webhook secret resolution and GitHub installation resolution look
-- a project up by its connected repo. They used to load every project and compare in memory; they
-- now run ProjectRepository.findByRepoOnProvider / findByRepo / findFirstByGithubInstallationId...,
-- which these indexes serve. The repo identity is matched case-insensitively (git hosts treat
-- owner/name that way), so the index is on lower(...) to match the queries' predicates exactly.
CREATE INDEX idx_projects_repo_lookup
    ON projects (lower(github_repo_owner), lower(github_repo_name), git_provider)
    WHERE github_repo_owner IS NOT NULL AND github_repo_name IS NOT NULL;

CREATE INDEX idx_projects_github_installation_id
    ON projects (github_installation_id)
    WHERE github_installation_id IS NOT NULL;
