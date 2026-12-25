-- Reverse of 0005. Handled/dismissed fold back into the legacy
-- cancelled+non-empty-message convention; client metadata is dropped.
CREATE TABLE suggestions_down (
    id          TEXT PRIMARY KEY,
    received    TEXT NOT NULL,
    category    TEXT NOT NULL CHECK (category IN ('feature', 'improvement', 'issue')),
    message     TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    status      TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'cancelled')),
    image       TEXT NOT NULL DEFAULT ''
);
INSERT INTO suggestions_down (id, received, category, message, device_hash, status, image)
SELECT id, received, category, message, device_hash,
       CASE WHEN status IN ('pending', 'cancelled') THEN status ELSE 'cancelled' END,
       image
FROM suggestions;
DROP TABLE suggestions;
ALTER TABLE suggestions_down RENAME TO suggestions;
CREATE INDEX suggestions_received ON suggestions (received DESC);
