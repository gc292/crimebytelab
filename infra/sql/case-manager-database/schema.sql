-- Cases, assignments, evidence metadata, chain of custody and audit trail (database `cases`).
-- Users are accounts of the Auth server, so `user_id` columns have no foreign key.
-- Tables belong to postgres; the application only gets the grants below.
-- Runs on every provision, so every statement must be repeatable.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE IF NOT EXISTS cases (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    number          TEXT        NOT NULL UNIQUE,
    title           TEXT        NOT NULL,                  -- plaintext label
    description_enc BYTEA,                                 -- AES-GCM with the case key
    requester       TEXT        NOT NULL,                  -- e.g. UNIC, PGJ, TJN, a private entity
    status          TEXT        NOT NULL DEFAULT 'open'
                    CHECK (status IN ('open', 'in_analysis', 'closed')),
    wrapped_key     BYTEA       NOT NULL,                  -- per-case data key, wrapped by the key in the keystore
    key_version     INTEGER     NOT NULL DEFAULT 1,
    created_by      UUID        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at       TIMESTAMPTZ
);

-- who may access each case
CREATE TABLE IF NOT EXISTS case_assignments (
    case_id     UUID        NOT NULL REFERENCES cases (id),
    user_id     UUID        NOT NULL,
    assigned_by UUID        NOT NULL,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at  TIMESTAMPTZ,
    PRIMARY KEY (case_id, user_id)
);

-- an evidence item belongs to exactly one case
CREATE TABLE IF NOT EXISTS evidence_items (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    case_id     UUID        NOT NULL REFERENCES cases (id),
    ref         TEXT        NOT NULL UNIQUE,               -- reference in the Evidence Manager
    name        TEXT        NOT NULL,
    size_bytes  BIGINT      NOT NULL CHECK (size_bytes >= 0),
    hash_algo   TEXT        NOT NULL DEFAULT 'SHA-256',
    hash        BYTEA       NOT NULL,                      -- plain hash, comparable with external ones
    mac         BYTEA       NOT NULL,                      -- HMAC-SHA256 over the row, key in the Case Manager's hmac.key
    acquired_by UUID        NOT NULL,
    acquired_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS evidence_items_case_id ON evidence_items (case_id);

CREATE TABLE IF NOT EXISTS integrity_checks (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    evidence_id   UUID        NOT NULL REFERENCES evidence_items (id),
    checked_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    trigger_event TEXT        NOT NULL CHECK (trigger_event IN ('ingest', 'access', 'transfer', 'scheduled')),
    computed_hash BYTEA       NOT NULL,
    ok            BOOLEAN     NOT NULL,
    checked_by    UUID
);

-- actions signed on the examiner's own machine
CREATE TABLE IF NOT EXISTS signed_actions (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    case_id         UUID        REFERENCES cases (id),     -- null when the action is not about a case
    evidence_id     UUID        REFERENCES evidence_items (id),
    action          TEXT        NOT NULL CHECK (action IN
                    ('case_assignment', 'assignment_revocation', 'evidence_transfer',
                     'evidence_download', 'certificate_revocation')),
    statement       BYTEA       NOT NULL,                  -- the exact signed bytes
    nonce           BYTEA       NOT NULL UNIQUE,           -- stops replaying a captured statement
    signature       BYTEA       NOT NULL,
    signer_user_id  UUID        NOT NULL,
    signer_cert_pem TEXT        NOT NULL,
    signer_cert_fp  BYTEA       NOT NULL,
    signed_at       TIMESTAMPTZ NOT NULL,                  -- as stated by the signer
    recorded_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- every handover of an evidence item; a transfer points at its signed action
CREATE TABLE IF NOT EXISTS custody_events (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    evidence_id      UUID        NOT NULL REFERENCES evidence_items (id),
    from_user        UUID,                                 -- NULL when the item is first acquired
    to_user          UUID        NOT NULL,
    reason           TEXT        NOT NULL,
    signed_action_id UUID        REFERENCES signed_actions (id),
    occurred_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS custody_events_evidence_id ON custody_events (evidence_id);

-- an administrator keeps this in sync with the Auth server
CREATE TABLE IF NOT EXISTS revoked_certs (
    serial      TEXT        PRIMARY KEY,
    revoked_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_by  UUID,
    reason      TEXT
);

-- append-only and hash-chained: each row stores the hash of the previous one
CREATE TABLE IF NOT EXISTS audit_log (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ts          TIMESTAMPTZ NOT NULL DEFAULT now(),
    user_id     UUID        NOT NULL,
    case_id     UUID,
    evidence_id UUID,
    op          TEXT        NOT NULL,
    source_ip   INET        NOT NULL,                      -- from X-Client-Origin
    token_id    TEXT        NOT NULL,                      -- JWT jti
    detail      JSONB,
    prev_hash   BYTEA       NOT NULL,
    row_hash    BYTEA       NOT NULL
);
CREATE INDEX IF NOT EXISTS audit_log_case_id ON audit_log (case_id);
CREATE INDEX IF NOT EXISTS audit_log_evidence_id ON audit_log (evidence_id);

-- Reports, result validation and case roles were dropped and the action `assignment_revocation` was added on 4 December. This brings
-- a database made before that to the same shape; on a new database every statement does nothing.
-- Only two roles exist (manager and examiner), so an assignment has no role of its own.
ALTER TABLE case_assignments DROP COLUMN IF EXISTS case_role;
ALTER TABLE signed_actions DROP COLUMN IF EXISTS report_id;
DROP TABLE IF EXISTS reports;
ALTER TABLE signed_actions DROP CONSTRAINT IF EXISTS signed_actions_action_check;
ALTER TABLE signed_actions ADD CONSTRAINT signed_actions_action_check
    CHECK (action IN ('case_assignment', 'assignment_revocation', 'evidence_transfer',
                      'evidence_download', 'certificate_revocation'));
-- Employees only reach the UI through the VPN (9 December), so internal/external said nothing: the
-- origin column was dropped, source_ip (the tunnel address) stays. Rows written before keep the hash
-- they were given, which covered their origin.
ALTER TABLE audit_log DROP COLUMN IF EXISTS origin;
-- A revocation of a certificate is not about any case.
ALTER TABLE signed_actions ALTER COLUMN case_id DROP NOT NULL;
ALTER TABLE cases DROP CONSTRAINT IF EXISTS cases_status_check;
ALTER TABLE cases ADD CONSTRAINT cases_status_check CHECK (status IN ('open', 'in_analysis', 'closed'));

CREATE OR REPLACE FUNCTION audit_chain() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE prev BYTEA;
BEGIN
    PERFORM pg_advisory_xact_lock(42);   -- serialises inserts: simple, a throughput ceiling
    SELECT row_hash INTO prev FROM audit_log ORDER BY id DESC LIMIT 1;
    NEW.prev_hash := COALESCE(prev, decode(repeat('00', 32), 'hex'));
    NEW.row_hash := digest(NEW.prev_hash || convert_to(concat_ws('|',
        NEW.id, to_char(NEW.ts AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US'),
        NEW.user_id, NEW.case_id, NEW.evidence_id, NEW.op, NEW.source_ip,
        NEW.token_id, NEW.detail), 'UTF8'), 'sha256');
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION no_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION '% is append-only', TG_TABLE_NAME; END $$;

DROP TRIGGER IF EXISTS audit_chain ON audit_log;
CREATE TRIGGER audit_chain BEFORE INSERT ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_chain();

DROP TRIGGER IF EXISTS audit_frozen ON audit_log;
CREATE TRIGGER audit_frozen BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION no_change();
DROP TRIGGER IF EXISTS evidence_frozen ON evidence_items;
CREATE TRIGGER evidence_frozen BEFORE UPDATE OR DELETE ON evidence_items
    FOR EACH ROW EXECUTE FUNCTION no_change();
DROP TRIGGER IF EXISTS signed_frozen ON signed_actions;
CREATE TRIGGER signed_frozen BEFORE UPDATE OR DELETE ON signed_actions
    FOR EACH ROW EXECUTE FUNCTION no_change();
DROP TRIGGER IF EXISTS checks_frozen ON integrity_checks;
CREATE TRIGGER checks_frozen BEFORE UPDATE OR DELETE ON integrity_checks
    FOR EACH ROW EXECUTE FUNCTION no_change();
DROP TRIGGER IF EXISTS custody_frozen ON custody_events;
CREATE TRIGGER custody_frozen BEFORE UPDATE OR DELETE ON custody_events
    FOR EACH ROW EXECUTE FUNCTION no_change();

GRANT SELECT, INSERT, UPDATE ON cases, case_assignments TO case_manager;
-- the Case Manager issues case numbers from this sequence, never from the client
CREATE SEQUENCE IF NOT EXISTS case_number_seq;
GRANT USAGE ON SEQUENCE case_number_seq TO case_manager;
-- append-only: original hashes and history can't be changed by the application
GRANT SELECT, INSERT ON evidence_items, integrity_checks, signed_actions, custody_events,
    revoked_certs, audit_log TO case_manager;
