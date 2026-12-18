#!/usr/bin/env python3
"""Backfill versioned images before switching clients to the new gallery."""
import argparse

import campus_service as service
from migrate import require_schema


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--browse", action="store_true", help="also generate 1080px browse images")
    args = parser.parse_args()
    require_schema()
    with service.database() as db:
        rows = db.execute("SELECT photo_id,original_path,thumb_revision,browse_revision "
                          "FROM cat_photos WHERE status='approved'").fetchall()
        covers = db.execute("SELECT cat_id,cover_path,cover_revision FROM cats "
                            "WHERE cover_path IS NOT NULL").fetchall()
        for photo_id, path, thumb, browse in rows:
            with db:
                db.execute("BEGIN IMMEDIATE")
                current = db.execute("SELECT original_path,thumb_revision,browse_revision FROM cat_photos "
                                     "WHERE photo_id=? AND status='approved'", (photo_id,)).fetchone()
                if current != (path, thumb, browse):
                    continue
                new_thumb = service.versioned_asset(path, "view", photo_id)
                new_browse = service.versioned_asset(path, "browse", photo_id) if args.browse else browse
                if (thumb, browse) != (new_thumb, new_browse):
                    db.execute("UPDATE cat_photos SET thumb_revision=?,browse_revision=? WHERE photo_id=?",
                               (new_thumb, new_browse, photo_id))
        for cat_id, path, old in covers:
            try:
                revision = service.versioned_asset(path, "covers", cat_id)
            except OSError:
                # Historical cover rows may point at an already removed file.
                continue
            if revision != old:
                db.execute("UPDATE cats SET cover_revision=? WHERE cat_id=? AND cover_path=? AND cover_revision=?",
                           (revision, cat_id, path, old))
                db.commit()
    print(f"photos={len(rows)} covers={len(covers)}")


if __name__ == "__main__":
    main()
