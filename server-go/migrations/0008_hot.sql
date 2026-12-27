-- 24h hot list (校园集市) snapshots, scheduled slots, run log and takedown list.
CREATE TABLE IF NOT EXISTS hot_slots (
    date           TEXT NOT NULL,
    slot           TEXT NOT NULL,              -- morning | evening
    planned_at     TEXT NOT NULL,              -- RFC3339 (Asia/Shanghai)
    status         TEXT NOT NULL DEFAULT 'pending', -- pending | running | succeeded | failed | skipped
    attempts       INTEGER NOT NULL DEFAULT 0,
    next_retry_at  TEXT,
    snapshot_id    INTEGER,
    updated_at     TEXT NOT NULL,
    PRIMARY KEY (date, slot)
);

CREATE TABLE IF NOT EXISTS hot_snapshots (
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    date           TEXT NOT NULL,              -- YYYY-MM-DD (Asia/Shanghai)
    slot           TEXT NOT NULL,              -- morning | evening
    captured_at    TEXT NOT NULL,              -- RFC3339 +08:00
    item_count     INTEGER NOT NULL,
    top_json       TEXT NOT NULL,              -- top 3 summary for history catalog
    payload_json   TEXT NOT NULL,              -- normalized board payload
    payload_sha256 TEXT NOT NULL,
    created_at     TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_hot_snapshots_edition ON hot_snapshots (date, slot, id DESC);
CREATE INDEX IF NOT EXISTS idx_hot_snapshots_id_desc ON hot_snapshots (id DESC);

CREATE TABLE IF NOT EXISTS hot_runs (
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    started_at       TEXT NOT NULL,
    finished_at      TEXT,
    trigger          TEXT NOT NULL,            -- schedule | retry | manual | token_refresh | startup
    date             TEXT,
    slot             TEXT,
    status           TEXT NOT NULL DEFAULT 'failed', -- success | partial | failed | skipped
    error_code       TEXT,
    error_message    TEXT,
    duration_ms      INTEGER,
    snapshot_id      INTEGER,
    detail_ok        INTEGER,
    detail_total     INTEGER,
    comments_ok      INTEGER,
    comments_total   INTEGER
);
CREATE INDEX IF NOT EXISTS idx_hot_runs_started ON hot_runs (started_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS hidden_threads (
    thread_id      TEXT PRIMARY KEY,
    hidden         INTEGER NOT NULL DEFAULT 1,
    reason         TEXT,
    created_at     TEXT NOT NULL,
    updated_at     TEXT NOT NULL
);
