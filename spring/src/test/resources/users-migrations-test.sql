-- Columns added by administrator migrations (project-agora-DB/mssql/migrations) rather than JPA entities.
-- Hibernate runs this after creating dbo.users, which the init script above cannot alter.
ALTER TABLE dbo.users ADD COLUMN IF NOT EXISTS adult_verified_at TIMESTAMP NULL;
ALTER TABLE dbo.users ADD COLUMN IF NOT EXISTS adult_verification_attempt VARCHAR(36) NULL;
ALTER TABLE dbo.users ADD COLUMN IF NOT EXISTS adult_verification_expires_at TIMESTAMP NULL;
-- project-agora-DB/mssql/migrations/2026-11-23-agent-terms.sql
CREATE TABLE IF NOT EXISTS dbo.agent_terms (version VARCHAR(40) NOT NULL PRIMARY KEY, body CLOB NOT NULL, published_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE IF NOT EXISTS dbo.agent_term_decisions (user_id INT NOT NULL REFERENCES dbo.users(user_id), terms_version VARCHAR(40) NOT NULL REFERENCES dbo.agent_terms(version), accepted BOOLEAN NOT NULL, decision_at TIMESTAMP NOT NULL, PRIMARY KEY (user_id, terms_version));
