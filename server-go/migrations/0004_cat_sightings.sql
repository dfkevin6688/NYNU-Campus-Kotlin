-- Structured, per-photo sighting provenance and replay-safe upload receipts.
CREATE TABLE cat_photo_sightings (
    photo_id TEXT PRIMARY KEY REFERENCES cat_photos(photo_id) ON DELETE CASCADE,
    area TEXT CHECK (area IN ('east','central','west')),
    area_source TEXT CHECK (area_source IN ('batch','photo','legacy_caption','manual')),
    captured_at TEXT,
    latitude REAL,
    longitude REAL,
    accuracy_m REAL,
    location_source TEXT CHECK (location_source IN ('exif','manual')),
    location_consent INTEGER NOT NULL DEFAULT 0 CHECK (location_consent IN (0,1)),
    CHECK ((latitude IS NULL) = (longitude IS NULL)),
    CHECK ((latitude IS NULL) OR (location_consent = 1)),
    CHECK ((latitude IS NULL) OR (accuracy_m IS NULL) OR (accuracy_m > 0))
);
CREATE INDEX cat_photo_sightings_public ON cat_photo_sightings(captured_at, area);

CREATE TABLE cat_upload_idempotency (
    principal TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    request_sha256 TEXT NOT NULL,
    response_status INTEGER NOT NULL,
    response_json TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY(principal, idempotency_key)
);
CREATE INDEX cat_upload_idempotency_created ON cat_upload_idempotency(created_at);


-- Deduplicate gallery membership so a single photo's primary attribution and
-- an explicit approved tag for the same cat never yield two member rows.
DROP VIEW IF EXISTS cat_gallery_members;
CREATE VIEW cat_gallery_members AS
    SELECT photo_id, cat_id FROM cat_photos WHERE status = 'approved' AND group_photo = 0
    UNION
    SELECT t.photo_id, t.cat_id FROM cat_photo_tags t JOIN cat_photos p ON p.photo_id = t.photo_id
    WHERE t.status = 'approved' AND p.status = 'approved';

INSERT INTO cat_photo_sightings(photo_id,area,area_source)
SELECT photo_id,
       CASE caption
           WHEN '拍摄区域：东区' THEN 'east'
           WHEN '拍摄区域：中区' THEN 'central'
           WHEN '拍摄区域：西区' THEN 'west'
       END,
       'legacy_caption'
FROM cat_photos
WHERE caption IN ('拍摄区域：东区','拍摄区域：中区','拍摄区域：西区');

CREATE TRIGGER sighting_insert_revision AFTER INSERT ON cat_photo_sightings
BEGIN
    UPDATE catalog_state SET revision=revision+1 WHERE id=1;
END;
CREATE TRIGGER sighting_update_revision AFTER UPDATE ON cat_photo_sightings
BEGIN
    UPDATE catalog_state SET revision=revision+1 WHERE id=1;
END;
CREATE TRIGGER sighting_delete_revision AFTER DELETE ON cat_photo_sightings
BEGIN
    UPDATE catalog_state SET revision=revision+1 WHERE id=1;
END;
