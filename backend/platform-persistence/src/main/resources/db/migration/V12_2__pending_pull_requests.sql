-- Audit #5: a change proposed as a pull request (protected environment) must not alter the served
-- definition before it merges. The row keeps serving the branch's current content; the open PR is
-- recorded here (with sync_status DIRTY) and cleared when the merge is synced.

ALTER TABLE agents ADD COLUMN pending_pr_url varchar(1024);
ALTER TABLE tools ADD COLUMN pending_pr_url varchar(1024);
ALTER TABLE knowledge_bases ADD COLUMN pending_pr_url varchar(1024);
ALTER TABLE functions ADD COLUMN pending_pr_url varchar(1024);
