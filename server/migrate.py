"""Initialize or upgrade the local SQLite database before starting the service."""
from campus_service import SCHEMA, database, schedule_media_cleanup

VERSION = 5

REVISION_SCHEMA = """
CREATE TABLE catalog_state(id INTEGER PRIMARY KEY CHECK(id=1), revision INTEGER NOT NULL);
INSERT INTO catalog_state VALUES (1,1);
CREATE INDEX cat_gallery_order ON cat_photos(cat_id,status,reviewed_at DESC,photo_id DESC);
"""

def require_schema():
    with database() as db:
        row = db.execute("SELECT MAX(version) FROM schema_migrations").fetchone()
        identity_tables = {r[0] for r in db.execute(
            "SELECT name FROM sqlite_master WHERE type='table' "
            "AND name IN ('mimi_identity_migrations','mimi_identity_policy','mimi_identity_canary','media_cleanup','note_review_basis')"
        )}
        if row[0] != VERSION or len(identity_tables) != 5:
            raise RuntimeError("Run migrate.py before starting NYNU")
        if db.execute("SELECT 1 FROM media_cleanup LIMIT 1").fetchone():
            schedule_media_cleanup(1)  # durable deferred files are also reclaimed after process restart

def migrate():
    with database() as db:
        # Keep all DDL and backfills in a single transaction. executescript
        # only opens it here; later statements use execute so it stays open.
        db.executescript("BEGIN IMMEDIATE;\n" + SCHEMA + """
        CREATE TABLE IF NOT EXISTS schema_migrations(
            version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL
        );
        """)
        version = db.execute("SELECT COALESCE(MAX(version),0) FROM schema_migrations").fetchone()[0]
        if version > VERSION:
            raise RuntimeError("Database schema is newer than this release")
        if version == VERSION:
            return
        if version < 1:
            for table, column, declaration in (
                ("cat_photos", "preview_path", "TEXT"),
                ("cats", "cover_path", "TEXT"),
                ("devices", "last_seen_epoch", "INTEGER"),
                ("suggestions", "device_hash", "TEXT"),
                ("suggestions", "status", "TEXT NOT NULL DEFAULT 'pending'"),
                ("cat_photos", "thumb_revision", "TEXT NOT NULL DEFAULT ''"),
                ("cat_photos", "browse_revision", "TEXT NOT NULL DEFAULT ''"),
                ("cats", "cover_revision", "TEXT NOT NULL DEFAULT ''"),
                ("cats", "gallery_revision", "INTEGER NOT NULL DEFAULT 1"),
            ):
                if column not in {row[1] for row in db.execute(f"PRAGMA table_info({table})")}:
                    db.execute(f"ALTER TABLE {table} ADD COLUMN {column} {declaration}")
            db.execute("UPDATE devices SET last_seen_epoch=CAST(strftime('%s', last_seen) AS INTEGER)")
            for statement in REVISION_SCHEMA.strip().split(";"):
                if statement.strip():
                    db.execute(statement)
            for table, columns in (
                ("cats", "name,status,cover_path,cover_revision"),
                ("cat_notes", "text"),
                ("cat_photos", "cat_id,status,reviewed_at,caption,thumb_revision,browse_revision"),
            ):
                for operation in ("INSERT", "UPDATE", "DELETE"):
                    event = f"UPDATE OF {columns}" if operation == "UPDATE" else operation
                    gallery = ""
                    if table == "cat_photos":
                        ids = "new.cat_id,old.cat_id" if operation == "UPDATE" else (
                            "old.cat_id" if operation == "DELETE" else "new.cat_id")
                        gallery = f"UPDATE cats SET gallery_revision=gallery_revision+1 WHERE cat_id IN ({ids});"
                    db.execute(f"""
                        CREATE TRIGGER {table}_revision_{operation.lower()} AFTER {event} ON {table}
                        BEGIN
                            {gallery}
                            UPDATE catalog_state SET revision=revision+1 WHERE id=1;
                        END
                    """)
        for table, column, declaration in (
            ("devices", "client_package", "TEXT NOT NULL DEFAULT ''"),
            ("devices", "client_channel", "TEXT NOT NULL DEFAULT ''"),
            ("suggestions", "image", "TEXT NOT NULL DEFAULT ''"),
            ("activity", "client", "TEXT NOT NULL DEFAULT ''"),
            ("feedback", "name", "TEXT NOT NULL DEFAULT ''"),
            ("rules", "name", "TEXT NOT NULL DEFAULT ''"),
        ):
            if column not in {row[1] for row in db.execute(f"PRAGMA table_info({table})")}:
                db.execute(f"ALTER TABLE {table} ADD COLUMN {column} {declaration}")
        for table, column, declaration in (
            ("cat_photos", "group_photo", "INTEGER NOT NULL DEFAULT 0"),
            ("cat_photos", "unknown_cats", "INTEGER NOT NULL DEFAULT 0"),
        ):
            if column not in {row[1] for row in db.execute(f"PRAGMA table_info({table})")}:
                db.execute(f"ALTER TABLE {table} ADD COLUMN {column} {declaration}")
        db.execute("""
            CREATE TABLE IF NOT EXISTS cat_photo_tags(
                tag_id TEXT PRIMARY KEY, photo_id TEXT NOT NULL, cat_id TEXT NOT NULL,
                device_hash TEXT NOT NULL, status TEXT NOT NULL, x REAL, y REAL,
                UNIQUE(photo_id, cat_id)
            )
        """)
        db.execute("CREATE INDEX IF NOT EXISTS photo_tags_gallery ON cat_photo_tags(cat_id,status,photo_id)")
        db.execute("""
            CREATE VIEW IF NOT EXISTS cat_gallery_members AS
                SELECT photo_id,cat_id FROM cat_photos WHERE status='approved' AND group_photo=0
                UNION ALL
                SELECT t.photo_id,t.cat_id FROM cat_photo_tags t JOIN cat_photos p USING(photo_id)
                WHERE t.status='approved' AND p.status='approved'
        """)
        db.execute("""
            CREATE VIEW IF NOT EXISTS review_photo_targets AS
                SELECT photo_id AS target_id,photo_id,device_hash,NULL AS x,NULL AS y,'photo' AS kind FROM cat_photos
                UNION ALL
                SELECT tag_id,photo_id,device_hash,x,y,'tag' FROM cat_photo_tags
        """)
        for operation, cat in (("INSERT", "new"), ("UPDATE OF status,x,y", "new"), ("DELETE", "old")):
            db.execute(f"""
                CREATE TRIGGER IF NOT EXISTS photo_tags_{operation.split()[0].lower()} AFTER {operation} ON cat_photo_tags
                BEGIN
                    UPDATE cats SET gallery_revision=gallery_revision+1
                    WHERE cat_id IN (
                        SELECT cat_id FROM cat_gallery_members WHERE photo_id={cat}.photo_id
                        UNION SELECT {cat}.cat_id
                    );
                    UPDATE catalog_state SET revision=revision+1 WHERE id=1;
                END
            """)
        db.execute("""
            CREATE TRIGGER IF NOT EXISTS photo_tagged_revision AFTER UPDATE OF reviewed_at, status, caption,
                thumb_revision, browse_revision, group_photo ON cat_photos
            BEGIN
                UPDATE cats SET gallery_revision=gallery_revision+1
                WHERE cat_id IN (SELECT cat_id FROM cat_photo_tags WHERE photo_id=new.photo_id);
            END
        """)
        db.execute("INSERT INTO schema_migrations VALUES (?,datetime('now'))", (VERSION,))

if __name__ == "__main__":
    migrate()
