-- Explicit suggestion workflow statuses plus client display metadata.
--
-- Before this migration "handled" was stored as status='cancelled' with a
-- non-empty message (user withdrawals clear message/image), so existing rows
-- can be converted losslessly. SQLite cannot alter a CHECK constraint, hence
-- the table rebuild.
CREATE TABLE suggestions_new (
    id             TEXT PRIMARY KEY,
    received       TEXT NOT NULL,
    category       TEXT NOT NULL CHECK (category IN ('feature', 'improvement', 'issue')),
    message        TEXT NOT NULL,
    device_hash    TEXT NOT NULL,
    status         TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'handled', 'dismissed', 'cancelled')),
    image          TEXT NOT NULL DEFAULT '',
    client_model   TEXT NOT NULL DEFAULT '',
    client_version TEXT NOT NULL DEFAULT '',
    os_version     TEXT NOT NULL DEFAULT ''
);
INSERT INTO suggestions_new (id, received, category, message, device_hash, status, image)
SELECT id, received, category, message, device_hash,
       CASE WHEN status = 'cancelled' AND message <> '' THEN 'handled' ELSE status END,
       image
FROM suggestions;
DROP TABLE suggestions;
ALTER TABLE suggestions_new RENAME TO suggestions;
CREATE INDEX suggestions_received ON suggestions (received DESC);
