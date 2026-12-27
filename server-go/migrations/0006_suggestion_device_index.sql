-- Personal feedback history filters by device and orders by received time.
-- A composite index lets SQLite seek per device instead of scanning all suggestions.
CREATE INDEX IF NOT EXISTS suggestions_device_received
    ON suggestions (device_hash, received DESC);
