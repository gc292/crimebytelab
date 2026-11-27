-- Accounts, login challenges and refresh tokens (database `auth`).
-- Tables belong to postgres; the application only gets the grants below.
-- Runs on every provision, so every statement must be repeatable.

CREATE TABLE IF NOT EXISTS users (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    username        TEXT        NOT NULL,
    display_name    TEXT        NOT NULL,
    -- bcrypt, cost 12 or higher; '!' is a placeholder nobody can log in with
    password_hash   TEXT        NOT NULL CHECK (password_hash = '!' OR password_hash LIKE '$2%'),
    role            TEXT        NOT NULL CHECK (role IN ('admin', 'manager', 'examiner')),
    failed_attempts INTEGER     NOT NULL DEFAULT 0,
    locked_until    TIMESTAMPTZ,              -- exponential backoff, not a hard lock
    disabled_at     TIMESTAMPTZ,              -- accounts are disabled, never deleted
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS users_username_key ON users (lower(username));

-- examiner certificates, issued by the Examiner CA
CREATE TABLE IF NOT EXISTS user_certs (
    id             UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id        UUID        NOT NULL REFERENCES users (id),
    cert_pem       TEXT        NOT NULL,
    fingerprint    BYTEA       NOT NULL UNIQUE,   -- SHA-256 of the DER encoding
    serial         TEXT        NOT NULL,
    not_before     TIMESTAMPTZ NOT NULL,
    not_after      TIMESTAMPTZ NOT NULL,
    revoked_at     TIMESTAMPTZ,
    revoked_reason TEXT
);

CREATE TABLE IF NOT EXISTS login_challenges (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    username      TEXT        NOT NULL,           -- as claimed; issued even for unknown users
    server_nonce  BYTEA       NOT NULL UNIQUE,    -- at least 16 random bytes
    client_nonce  BYTEA       NOT NULL,
    client_origin INET        NOT NULL,
    issued_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at    TIMESTAMPTZ NOT NULL,           -- about 60 seconds
    consumed_at   TIMESTAMPTZ
);
-- A challenge is single use, consumed atomically:
--   UPDATE login_challenges SET consumed_at = now()
--   WHERE id = $1 AND consumed_at IS NULL AND expires_at > now() RETURNING *;

CREATE TABLE IF NOT EXISTS refresh_tokens (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID        NOT NULL REFERENCES users (id),
    family_id  UUID        NOT NULL,              -- one family per login
    token_hash BYTEA       NOT NULL UNIQUE,       -- SHA-256 of a random 256-bit value
    issued_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    rotated_at TIMESTAMPTZ,                       -- set on use; presenting it again revokes the family
    revoked_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS refresh_tokens_user_id ON refresh_tokens (user_id);

-- authentication audit trail, append-only
CREATE TABLE IF NOT EXISTS auth_log (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ts            TIMESTAMPTZ NOT NULL DEFAULT now(),
    user_id       UUID,
    username      TEXT,
    event         TEXT        NOT NULL CHECK (event IN
                  ('challenge', 'login_ok', 'login_fail', 'refresh', 'logout', 'lockout', 'cert_revoked')),
    client_origin INET,
    detail        JSONB
);

CREATE OR REPLACE FUNCTION no_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION '% is append-only', TG_TABLE_NAME; END $$;

DROP TRIGGER IF EXISTS auth_log_frozen ON auth_log;
CREATE TRIGGER auth_log_frozen BEFORE UPDATE OR DELETE ON auth_log
    FOR EACH ROW EXECUTE FUNCTION no_change();

GRANT SELECT, INSERT, UPDATE ON users, user_certs, refresh_tokens TO auth_server;
GRANT SELECT, INSERT, UPDATE, DELETE ON login_challenges TO auth_server;  -- expired rows are purged
GRANT SELECT, INSERT ON auth_log TO auth_server;
