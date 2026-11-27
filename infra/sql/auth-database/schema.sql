-- Employee accounts and authentication audit trail.
-- Tables belong to postgres; the application only gets the grants below.

CREATE TABLE IF NOT EXISTS employees (
    id            INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username      TEXT        NOT NULL UNIQUE,
    full_name     TEXT        NOT NULL,
    password_hash TEXT        NOT NULL,
    role          TEXT        NOT NULL CHECK (role IN ('admin', 'manager', 'examiner')),
    active        BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS audit_log (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    username    TEXT        NOT NULL,
    action      TEXT        NOT NULL,
    origin      INET
);

-- accounts are deactivated, never deleted
GRANT SELECT, INSERT, UPDATE ON employees TO auth_server;
-- append-only
GRANT SELECT, INSERT ON audit_log TO auth_server;
