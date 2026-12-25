-- Manual rollback for 0004_cat_sightings.sql.
-- Run in a maintenance window after taking a backup; this drops structured
-- sighting evidence and upload idempotency receipts.
DROP TRIGGER IF EXISTS sighting_insert_revision;
DROP TRIGGER IF EXISTS sighting_update_revision;
DROP TRIGGER IF EXISTS sighting_delete_revision;
DROP INDEX IF EXISTS cat_upload_idempotency_created;
DROP TABLE IF EXISTS cat_upload_idempotency;
DROP INDEX IF EXISTS cat_photo_sightings_public;
DROP TABLE IF EXISTS cat_photo_sightings;

-- Restore the original membership view (with UNION ALL) used by 0001.
DROP VIEW IF EXISTS cat_gallery_members;
CREATE VIEW cat_gallery_members AS
    SELECT photo_id, cat_id FROM cat_photos WHERE status = 'approved' AND group_photo = 0
    UNION ALL
    SELECT t.photo_id, t.cat_id FROM cat_photo_tags t JOIN cat_photos p ON p.photo_id = t.photo_id
    WHERE t.status = 'approved' AND p.status = 'approved';

DELETE FROM schema_migrations WHERE version = 4;
