-- 0002: 65-cat production seed support + editable aliases.
-- aliases: free-form alias text kept from the old 57-cat seed for the 25 cats
-- that had one; editable in the admin console.
-- seed_state: one-row marker written atomically by the seed importer so that a
-- second run is a strict no-op and never overwrites later admin edits.

ALTER TABLE cats ADD COLUMN aliases TEXT NOT NULL DEFAULT '';

CREATE TABLE seed_state (
    id            INTEGER PRIMARY KEY CHECK (id = 1),
    seed_version  TEXT NOT NULL,
    seed_sha256   TEXT NOT NULL,
    applied_at    TEXT NOT NULL,
    cat_count     INTEGER NOT NULL CHECK (cat_count > 0),
    catalog_revision INTEGER NOT NULL
);
