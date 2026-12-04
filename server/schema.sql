CREATE TABLE IF NOT EXISTS yl_ledgers (
    name text PRIMARY KEY,
    id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    head bigint NOT NULL DEFAULT 0 CHECK (head >= 0)
);
CREATE TABLE IF NOT EXISTS yl_changes (
    ledger_id uuid NOT NULL REFERENCES yl_ledgers (id),
    revision bigint NOT NULL CHECK (revision > 0),
    op_id uuid NOT NULL,
    fingerprint bytea NOT NULL CHECK (octet_length(fingerprint) = 32),
    record jsonb NOT NULL,
    PRIMARY KEY (ledger_id, revision),
    UNIQUE (ledger_id, op_id)
);
CREATE TABLE IF NOT EXISTS yl_records (
    ledger_id uuid NOT NULL,
    id uuid NOT NULL,
    revision bigint NOT NULL,
    PRIMARY KEY (ledger_id, id),
    FOREIGN KEY (ledger_id, revision) REFERENCES yl_changes (ledger_id, revision)
);
