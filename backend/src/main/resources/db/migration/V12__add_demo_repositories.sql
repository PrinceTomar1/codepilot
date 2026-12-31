-- Demo repositories: a public open-source project the server indexes by itself (from its public
-- source archive, with no GitHub token), so every signed-in user can try CodePilot without
-- connecting a repository of their own. A demo repository belongs to no user and is read-only
-- (see DemoRepositoryService).
ALTER TABLE code_repositories ADD COLUMN is_demo BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE code_repositories ALTER COLUMN user_id DROP NOT NULL;
ALTER TABLE code_repositories ADD CONSTRAINT chk_code_repositories_owner_or_demo
    CHECK (is_demo OR user_id IS NOT NULL);

-- One demo row per project, so two instances starting at once (deploys briefly overlap) can't
-- both create it.
CREATE UNIQUE INDEX uq_code_repositories_demo_project
    ON code_repositories (lower(github_owner), lower(github_repo)) WHERE is_demo;
