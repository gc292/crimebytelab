-- Login sessions of the employee UI server.

CREATE TABLE IF NOT EXISTS sessions (
    -- SHA-256 of the session token: a leaked table doesn't expose usable tokens
    token_hash TEXT        PRIMARY KEY CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    username   TEXT        NOT NULL,
    origin     INET,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS sessions_expires_at ON sessions (expires_at);

GRANT SELECT, INSERT, UPDATE, DELETE ON sessions TO employee_ui;
