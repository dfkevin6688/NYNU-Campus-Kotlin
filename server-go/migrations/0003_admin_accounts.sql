CREATE TABLE admin_accounts (
    username TEXT PRIMARY KEY,
    password_hash BLOB NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1 CHECK (enabled IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TRIGGER cats_revision_aliases AFTER UPDATE OF aliases ON cats
WHEN OLD.aliases != NEW.aliases
BEGIN
    UPDATE catalog_state SET revision=revision+1 WHERE id=1;
END;
