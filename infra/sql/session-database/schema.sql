-- Login sessions of the employee UI server (database `sessions`).
-- Tables belong to postgres; the application only gets the grants below.
-- Runs on every provision, so every statement must be repeatable.

CREATE TABLE IF NOT EXISTS sessions (
    id_hash           BYTEA       PRIMARY KEY CHECK (octet_length(id_hash) = 32), -- SHA-256 of the cookie value
    user_id           UUID        NOT NULL,
    role              TEXT        NOT NULL,
    access_token_enc  BYTEA       NOT NULL,   -- AES-GCM (nonce || ciphertext), key in the UI keystore
    access_expires_at TIMESTAMPTZ NOT NULL,
    refresh_token_enc BYTEA       NOT NULL,   -- same
    client_origin     INET        NOT NULL,
    user_agent        TEXT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    idle_expires_at   TIMESTAMPTZ NOT NULL,
    expires_at        TIMESTAMPTZ NOT NULL,   -- absolute lifetime
    revoked_at        TIMESTAMPTZ,
    revoked_reason    TEXT,
    CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS sessions_user_id ON sessions (user_id);
CREATE INDEX IF NOT EXISTS sessions_expires_at ON sessions (expires_at);

GRANT SELECT, INSERT, UPDATE, DELETE ON sessions TO employee_ui;
