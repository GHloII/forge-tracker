ALTER TABLE mcp_oauth_codes ADD COLUMN client_id TEXT NOT NULL DEFAULT 'forge-codex';
ALTER TABLE mcp_oauth_codes ADD COLUMN redirect_uri TEXT NOT NULL DEFAULT 'http://127.0.0.1:3219/callback';
ALTER TABLE mcp_oauth_refresh_tokens ADD COLUMN client_id TEXT NOT NULL DEFAULT 'forge-codex';
