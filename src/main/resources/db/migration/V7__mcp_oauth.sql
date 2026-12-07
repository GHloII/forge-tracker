CREATE TABLE mcp_oauth_codes (
  hash TEXT PRIMARY KEY,
  challenge TEXT NOT NULL,
  account_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  projects TEXT NOT NULL,
  expires_at TEXT NOT NULL
);

CREATE TABLE mcp_oauth_refresh_tokens (
  hash TEXT PRIMARY KEY,
  token_id INTEGER NOT NULL REFERENCES tokens(id) ON DELETE CASCADE,
  expires_at TEXT NOT NULL,
  used INTEGER NOT NULL DEFAULT 0 CHECK (used IN (0, 1))
);
