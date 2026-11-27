-- Cases, assignments, evidence metadata and chain of custody.
-- Usernames refer to accounts in the auth database, so there is no foreign key.

CREATE TABLE IF NOT EXISTS cases (
    id         INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reference  TEXT        NOT NULL UNIQUE,
    requester  TEXT        NOT NULL CHECK (requester IN ('UNIC', 'PGJ', 'PRIVATE')),
    title      TEXT        NOT NULL,
    status     TEXT        NOT NULL DEFAULT 'open'
               CHECK (status IN ('open', 'in_analysis', 'reported', 'closed')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- who may access each case
CREATE TABLE IF NOT EXISTS case_assignments (
    case_id     INTEGER     NOT NULL REFERENCES cases (id),
    username    TEXT        NOT NULL,
    assigned_by TEXT        NOT NULL,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (case_id, username)
);

CREATE TABLE IF NOT EXISTS evidence (
    id          INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    case_id     INTEGER     NOT NULL REFERENCES cases (id),
    description TEXT        NOT NULL,
    sha256      TEXT        NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    acquired_by TEXT        NOT NULL,
    acquired_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (case_id, sha256)
);

CREATE TABLE IF NOT EXISTS custody_events (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    evidence_id INTEGER     NOT NULL REFERENCES evidence (id),
    from_user   TEXT        NOT NULL,
    to_user     TEXT        NOT NULL,
    reason      TEXT        NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS audit_log (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    username    TEXT        NOT NULL,
    action      TEXT        NOT NULL,
    case_id     INTEGER     REFERENCES cases (id),
    origin      INET
);

GRANT SELECT, INSERT, UPDATE ON cases TO case_manager;
GRANT SELECT, INSERT, DELETE ON case_assignments TO case_manager;
-- append-only: original hashes and history can't be changed by the application
GRANT SELECT, INSERT ON evidence, custody_events, audit_log TO case_manager;
