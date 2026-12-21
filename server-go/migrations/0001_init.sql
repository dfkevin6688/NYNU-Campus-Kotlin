-- 南师一览 Go 后端初始 schema（v1）
-- 以旧 Python 服务 schema v5 的业务语义为基础重新设计：
--   * 统一命名、补充 CHECK/UNIQUE/外键约束；
--   * 媒体路径改为相对 NYNU_CAT_DIR 的 POSIX 相对路径；
--   * 原图保存 SHA-256 供完整性与迁移核对；
--   * 用触发器维护 catalog_state.revision 与 cats.gallery_revision（与旧实现语义一致）。

CREATE TABLE catalog_state (
    id       INTEGER PRIMARY KEY CHECK (id = 1),
    revision INTEGER NOT NULL DEFAULT 1
);
INSERT INTO catalog_state (id, revision) VALUES (1, 1);

CREATE TABLE devices (
    device_hash    TEXT PRIMARY KEY,
    device_code    TEXT NOT NULL UNIQUE,
    role           TEXT NOT NULL DEFAULT 'user' CHECK (role IN ('user', 'reviewer', 'admin')),
    status         TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'blocked')),
    first_seen     TEXT NOT NULL,
    last_seen      TEXT NOT NULL,
    last_seen_epoch INTEGER NOT NULL DEFAULT 0,
    client_package TEXT NOT NULL DEFAULT '',
    client_channel TEXT NOT NULL DEFAULT ''
);
CREATE INDEX devices_last_seen ON devices (last_seen DESC, device_code);

CREATE TABLE cats (
    cat_id           TEXT PRIMARY KEY,
    name             TEXT NOT NULL,
    status           TEXT NOT NULL DEFAULT 'pending'
                     CHECK (status IN ('campus', 'adopted', 'missing', 'pending', 'deceased')),
    created_at       TEXT NOT NULL,
    cover_path       TEXT,
    cover_revision   TEXT NOT NULL DEFAULT '',
    gallery_revision INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE cat_notes (
    cat_id     TEXT PRIMARY KEY REFERENCES cats (cat_id) ON DELETE CASCADE,
    text       TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    updated_by TEXT NOT NULL DEFAULT ''
);

CREATE TABLE cat_photos (
    photo_id        TEXT PRIMARY KEY,
    cat_id          TEXT NOT NULL REFERENCES cats (cat_id),
    device_hash     TEXT NOT NULL,
    original_path   TEXT NOT NULL,
    thumb_path      TEXT NOT NULL,
    caption         TEXT NOT NULL DEFAULT '',
    status          TEXT NOT NULL DEFAULT 'pending'
                    CHECK (status IN ('pending', 'approved', 'rejected', 'cancelled')),
    created_at      TEXT NOT NULL,
    reviewed_at     TEXT,
    thumb_revision  TEXT NOT NULL DEFAULT '',
    browse_revision TEXT NOT NULL DEFAULT '',
    group_photo     INTEGER NOT NULL DEFAULT 0 CHECK (group_photo IN (0, 1)),
    unknown_cats    INTEGER NOT NULL DEFAULT 0 CHECK (unknown_cats IN (0, 1)),
    original_sha256 TEXT NOT NULL DEFAULT ''
);
CREATE INDEX cat_photos_device ON cat_photos (device_hash, created_at DESC, photo_id DESC);
CREATE INDEX cat_photos_status ON cat_photos (status);

CREATE TABLE cat_photo_tags (
    tag_id      TEXT PRIMARY KEY,
    photo_id    TEXT NOT NULL REFERENCES cat_photos (photo_id) ON DELETE CASCADE,
    cat_id      TEXT NOT NULL REFERENCES cats (cat_id),
    device_hash TEXT NOT NULL,
    status      TEXT NOT NULL CHECK (status IN ('pending', 'approved', 'rejected', 'removed')),
    x           REAL,
    y           REAL,
    UNIQUE (photo_id, cat_id)
);
CREATE INDEX photo_tags_gallery ON cat_photo_tags (cat_id, status, photo_id);

CREATE TABLE cat_photo_likes (
    photo_id    TEXT NOT NULL REFERENCES cat_photos (photo_id) ON DELETE CASCADE,
    device_hash TEXT NOT NULL,
    created_at  TEXT NOT NULL,
    PRIMARY KEY (photo_id, device_hash)
);

CREATE TABLE cat_votes (
    day         TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    cat_id      TEXT NOT NULL REFERENCES cats (cat_id),
    votes       INTEGER NOT NULL,
    updated_at  TEXT NOT NULL,
    PRIMARY KEY (day, device_hash, cat_id)
);
CREATE INDEX cat_votes_day_cat ON cat_votes (day, cat_id);

CREATE TABLE review_tasks (
    task_id       TEXT PRIMARY KEY,
    target_type   TEXT NOT NULL CHECK (target_type IN ('photo', 'tag', 'note', 'appeal')),
    target_id     TEXT NOT NULL,
    claimed_cat_id TEXT NOT NULL REFERENCES cats (cat_id),
    status        TEXT NOT NULL DEFAULT 'pending'
                  CHECK (status IN ('pending', 'approved', 'rejected', 'superseded')),
    votes_for     INTEGER NOT NULL DEFAULT 0,
    votes_against INTEGER NOT NULL DEFAULT 0,
    votes_skip    INTEGER NOT NULL DEFAULT 0,
    quorum        INTEGER NOT NULL DEFAULT 5,
    created_at    TEXT NOT NULL,
    decided_at    TEXT
);
CREATE INDEX review_tasks_status ON review_tasks (status, target_type, created_at);
CREATE INDEX review_tasks_target ON review_tasks (target_type, target_id);

CREATE TABLE review_votes (
    task_id     TEXT NOT NULL REFERENCES review_tasks (task_id) ON DELETE CASCADE,
    device_hash TEXT NOT NULL,
    vote        TEXT NOT NULL CHECK (vote IN ('yes', 'no', 'skip')),
    created_at  TEXT NOT NULL,
    PRIMARY KEY (task_id, device_hash)
);

CREATE TABLE note_review_basis (
    task_id TEXT PRIMARY KEY REFERENCES review_tasks (task_id) ON DELETE CASCADE,
    basis   TEXT NOT NULL,
    recheck INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE cat_note_revisions (
    revision_id TEXT PRIMARY KEY,
    cat_id      TEXT NOT NULL REFERENCES cats (cat_id),
    text        TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    status      TEXT NOT NULL DEFAULT 'pending',
    created_at  TEXT NOT NULL,
    reviewed_at TEXT
);

CREATE TABLE appeals (
    appeal_id      TEXT PRIMARY KEY,
    target_type    TEXT NOT NULL CHECK (target_type IN ('cat', 'photo', 'note')),
    target_id      TEXT NOT NULL,
    reason_type    TEXT NOT NULL,
    detail         TEXT NOT NULL DEFAULT '',
    contact        TEXT NOT NULL DEFAULT '',
    suggest_name   TEXT NOT NULL DEFAULT '',
    suggest_status TEXT NOT NULL DEFAULT '',
    device_hash    TEXT NOT NULL,
    status         TEXT NOT NULL DEFAULT 'pending',
    created_at     TEXT NOT NULL,
    resolved_at    TEXT
);
CREATE INDEX appeals_status ON appeals (status, created_at DESC);

CREATE TABLE cat_change_log (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    cat_id    TEXT NOT NULL,
    field     TEXT NOT NULL,
    old_value TEXT NOT NULL DEFAULT '',
    new_value TEXT NOT NULL DEFAULT '',
    source    TEXT NOT NULL DEFAULT '',
    actor     TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL
);
CREATE INDEX cat_change_log_cat ON cat_change_log (cat_id);

CREATE TABLE media_cleanup (
    path     TEXT PRIMARY KEY,
    photo_id TEXT NOT NULL,
    stamp    TEXT NOT NULL,
    next_try INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE suggestions (
    id          TEXT PRIMARY KEY,
    received    TEXT NOT NULL,
    category    TEXT NOT NULL CHECK (category IN ('feature', 'improvement', 'issue')),
    message     TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    status      TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'cancelled')),
    image       TEXT NOT NULL DEFAULT ''
);
CREATE INDEX suggestions_received ON suggestions (received DESC);

CREATE TABLE batches (
    id       TEXT PRIMARY KEY,
    received TEXT NOT NULL
);

CREATE TABLE activity (
    day     TEXT NOT NULL,
    install TEXT NOT NULL,
    version TEXT NOT NULL,
    event   TEXT NOT NULL,
    target  TEXT NOT NULL,
    n       INTEGER NOT NULL,
    client  TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (day, install, version, event, target)
);
CREATE INDEX activity_day ON activity (day);

CREATE TABLE feedback (
    id     INTEGER PRIMARY KEY AUTOINCREMENT,
    term   TEXT NOT NULL,
    course TEXT NOT NULL,
    method TEXT NOT NULL,
    name   TEXT NOT NULL DEFAULT '',
    UNIQUE (term, course, method)
);

CREATE TABLE rules (
    term   TEXT NOT NULL,
    course TEXT NOT NULL,
    method TEXT NOT NULL,
    name   TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (term, course)
);

CREATE TABLE error_reports (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    received     TEXT NOT NULL,
    version      TEXT NOT NULL,
    version_code INTEGER NOT NULL,
    device       TEXT NOT NULL,
    kind         TEXT NOT NULL,
    phase        TEXT NOT NULL,
    code         TEXT NOT NULL,
    message      TEXT NOT NULL,
    detail       TEXT NOT NULL
);
CREATE INDEX error_reports_received ON error_reports (received);
CREATE INDEX error_reports_kind ON error_reports (kind);

-- 设备身份一次性迁移回执（对应旧 Python 的 mimi_identity_* 三张表）
CREATE TABLE identity_migrations (
    legacy_hash    TEXT PRIMARY KEY,
    canonical_hash TEXT NOT NULL UNIQUE,
    device_code    TEXT NOT NULL,
    migrated_at    TEXT NOT NULL,
    CHECK (legacy_hash <> canonical_hash)
);
CREATE TABLE identity_policy (
    id         INTEGER PRIMARY KEY CHECK (id = 1),
    accept_new INTEGER NOT NULL DEFAULT 0 CHECK (accept_new IN (0, 1))
);
INSERT OR IGNORE INTO identity_policy (id, accept_new) VALUES (1, 0);
CREATE TABLE identity_canary (
    id             INTEGER PRIMARY KEY CHECK (id = 1),
    legacy_hash    TEXT NOT NULL CHECK (length(legacy_hash) = 64),
    canonical_hash TEXT NOT NULL CHECK (length(canonical_hash) = 64),
    expires_epoch  INTEGER NOT NULL CHECK (expires_epoch > 0),
    CHECK (legacy_hash <> canonical_hash)
);

CREATE VIEW cat_gallery_members AS
    SELECT photo_id, cat_id FROM cat_photos WHERE status = 'approved' AND group_photo = 0
    UNION ALL
    SELECT t.photo_id, t.cat_id FROM cat_photo_tags t JOIN cat_photos p ON p.photo_id = t.photo_id
    WHERE t.status = 'approved' AND p.status = 'approved';

CREATE VIEW review_photo_targets AS
    SELECT photo_id AS target_id, photo_id, device_hash, NULL AS x, NULL AS y, 'photo' AS kind FROM cat_photos
    UNION ALL
    SELECT tag_id, photo_id, device_hash, x, y, 'tag' FROM cat_photo_tags;

-- 目录 / 相册修订号触发器（与旧实现语义一致）
CREATE TRIGGER cats_revision_insert AFTER INSERT ON cats
BEGIN
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER cats_revision_update AFTER UPDATE OF name, status, cover_path, cover_revision ON cats
BEGIN
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER cats_revision_delete AFTER DELETE ON cats
BEGIN
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;

CREATE TRIGGER cat_notes_revision_insert AFTER INSERT ON cat_notes
BEGIN
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER cat_notes_revision_update AFTER UPDATE OF text ON cat_notes
BEGIN
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER cat_notes_revision_delete AFTER DELETE ON cat_notes
BEGIN
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;

CREATE TRIGGER cat_photos_revision_insert AFTER INSERT ON cat_photos
BEGIN
    UPDATE cats SET gallery_revision = gallery_revision + 1 WHERE cat_id IN (new.cat_id);
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER cat_photos_revision_update AFTER UPDATE OF cat_id, status, reviewed_at, caption, thumb_revision, browse_revision ON cat_photos
BEGIN
    UPDATE cats SET gallery_revision = gallery_revision + 1 WHERE cat_id IN (new.cat_id, old.cat_id);
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER cat_photos_revision_delete AFTER DELETE ON cat_photos
BEGIN
    UPDATE cats SET gallery_revision = gallery_revision + 1 WHERE cat_id IN (old.cat_id);
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;

CREATE TRIGGER photo_tags_insert AFTER INSERT ON cat_photo_tags
BEGIN
    UPDATE cats SET gallery_revision = gallery_revision + 1
    WHERE cat_id IN (
        SELECT cat_id FROM cat_gallery_members WHERE photo_id = new.photo_id
        UNION SELECT new.cat_id
    );
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER photo_tags_update AFTER UPDATE OF status, x, y ON cat_photo_tags
BEGIN
    UPDATE cats SET gallery_revision = gallery_revision + 1
    WHERE cat_id IN (
        SELECT cat_id FROM cat_gallery_members WHERE photo_id = new.photo_id
        UNION SELECT new.cat_id
        UNION SELECT old.cat_id
    );
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;
CREATE TRIGGER photo_tags_delete AFTER DELETE ON cat_photo_tags
BEGIN
    UPDATE cats SET gallery_revision = gallery_revision + 1
    WHERE cat_id IN (
        SELECT cat_id FROM cat_gallery_members WHERE photo_id = old.photo_id
        UNION SELECT old.cat_id
    );
    UPDATE catalog_state SET revision = revision + 1 WHERE id = 1;
END;

CREATE TRIGGER photo_tagged_revision AFTER UPDATE OF reviewed_at, status, caption,
    thumb_revision, browse_revision, group_photo ON cat_photos
BEGIN
    UPDATE cats SET gallery_revision = gallery_revision + 1
    WHERE cat_id IN (SELECT cat_id FROM cat_photo_tags WHERE photo_id = new.photo_id);
END;
