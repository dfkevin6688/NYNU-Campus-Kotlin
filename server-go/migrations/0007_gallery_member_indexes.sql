-- Gallery membership and sighting snapshots filter approved rows by cat.
-- Partial covering-style indexes let SQLite seek each UNION branch by cat_id.
CREATE INDEX IF NOT EXISTS cat_photos_gallery_member
    ON cat_photos (cat_id, photo_id)
    WHERE status = 'approved' AND group_photo = 0;
CREATE INDEX IF NOT EXISTS cat_photo_tags_gallery_member
    ON cat_photo_tags (cat_id, photo_id)
    WHERE status = 'approved';
