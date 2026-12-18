"""One-time transactional transfer of a proven Mimi device identity.

A receipt retires the old credential and makes a lost HTTP reply retryable
with the same pair. Raw credentials never reach this module.
"""

PROTOCOL = "preserve_history_v1"

SCHEMA = """
CREATE TABLE IF NOT EXISTS mimi_identity_migrations (
    legacy_hash TEXT PRIMARY KEY NOT NULL,
    canonical_hash TEXT NOT NULL UNIQUE,
    device_code TEXT NOT NULL,
    CHECK (legacy_hash <> canonical_hash)
);
CREATE TABLE IF NOT EXISTS mimi_identity_policy (
    id INTEGER PRIMARY KEY CHECK (id=1),
    accept_new INTEGER NOT NULL CHECK (accept_new IN (0,1))
);
INSERT OR IGNORE INTO mimi_identity_policy (id,accept_new) VALUES (1,0);
CREATE TABLE IF NOT EXISTS mimi_identity_canary (
    id INTEGER PRIMARY KEY CHECK (id=1),
    legacy_hash TEXT NOT NULL CHECK (length(legacy_hash)=64 AND legacy_hash NOT GLOB '*[^0-9a-f]*'),
    canonical_hash TEXT NOT NULL CHECK (length(canonical_hash)=64 AND canonical_hash NOT GLOB '*[^0-9a-f]*'),
    expires_epoch INTEGER NOT NULL CHECK (typeof(expires_epoch)='integer' AND expires_epoch>0),
    CHECK (legacy_hash <> canonical_hash)
);
"""

# Real business owners only; cat_notes.updated_by and cat_change_log.actor
# are historical audit attributions and are intentionally not rewritten.
OWNED_TABLES = (
    "cat_photos", "cat_photo_tags", "cat_photo_likes", "cat_votes",
    "review_votes", "cat_note_revisions", "appeals", "suggestions",
)


class MigrationDenied(ValueError):
    """Public denial status, stable code and a non-identifying message."""


def conflict():
    raise MigrationDenied(409, "identity_migration_conflict", "无法安全迁移设备记录")


def is_retired(db, digest):
    return db.execute(
        "SELECT 1 FROM mimi_identity_migrations WHERE legacy_hash=?", (digest,)
    ).fetchone() is not None


def is_protected(db, digest):
    return is_retired(db, digest) or db.execute(
        "SELECT 1 FROM mimi_identity_migrations WHERE canonical_hash=?", (digest,)
    ).fetchone() is not None


def lock_write(db, digest):
    # Initial permission checks may precede a concurrent transfer. Check
    # retirement under the same SQLite write lock used by the migration.
    db.execute("BEGIN IMMEDIATE")
    if is_retired(db, digest):
        raise ValueError("device blocked")


def transfer(db, legacy_hash, canonical_hash, requested_code, stamp, epoch):
    db.execute("BEGIN IMMEDIATE")
    if legacy_hash == canonical_hash:
        conflict()

    # Do not permit a receipt to be reused across targets, chained or reversed.
    receipt = db.execute(
        "SELECT canonical_hash, device_code FROM mimi_identity_migrations WHERE legacy_hash=?",
        (legacy_hash,),
    ).fetchone()
    if receipt:
        if receipt[0] != canonical_hash or (requested_code and requested_code != receipt[1]):
            conflict()
        row = device(db, canonical_hash)
        if row is None or row[0] != receipt[1]:
            conflict()
        require_active(row)
        return row

    # Only an explicitly approved exact pair may start a new migration. Check
    # expiration at the database after obtaining the lock, not using the stale
    # request timestamp, which may precede a write wait.
    permitted = db.execute(
        """SELECT 1 FROM mimi_identity_policy AS p JOIN mimi_identity_canary AS c ON p.id=c.id
           WHERE p.id=1 AND p.accept_new=1 AND c.legacy_hash=? AND c.canonical_hash=?
             AND c.expires_epoch>CAST(strftime('%s','now') AS INTEGER)""",
        (legacy_hash, canonical_hash),
    ).fetchone()
    if permitted is None:
        raise MigrationDenied(503, "identity_migration_paused", "设备历史迁移暂时暂停")

    old = device(db, legacy_hash)
    if old is None:
        raise MigrationDenied(404, "legacy_identity_not_found", "没有可迁移的旧设备记录")
    require_active(old)
    if requested_code and requested_code != old[0]:
        conflict()
    if is_protected(db, legacy_hash) or is_protected(db, canonical_hash) or device(db, canonical_hash):
        conflict()

    # An unregistered destination can still own detached history.
    for table in OWNED_TABLES:
        if db.execute(f"SELECT 1 FROM {table} WHERE device_hash=? LIMIT 1",
                      (canonical_hash,)).fetchone():
            conflict()

    for table in OWNED_TABLES:
        db.execute(f"UPDATE {table} SET device_hash=? WHERE device_hash=?",
                   (canonical_hash, legacy_hash))
    db.execute("UPDATE devices SET device_hash=?, last_seen=?, last_seen_epoch=? WHERE device_hash=?",
               (canonical_hash, stamp, epoch, legacy_hash))
    db.execute("INSERT INTO mimi_identity_migrations VALUES (?,?,?)",
               (legacy_hash, canonical_hash, old[0]))
    # The database context commits all steps before emitting the HTTP reply.
    # An exception rolls back the receipt, identity, and all owner moves.
    return old


def device(db, digest):
    return db.execute("SELECT device_code, role, status FROM devices WHERE device_hash=?", (digest,)).fetchone()


def require_active(row):
    if row[2] != "active":
        raise MigrationDenied(403, "forbidden", "没有权限执行此操作")
