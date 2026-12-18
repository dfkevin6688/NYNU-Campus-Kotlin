"""Create a ZIP of approved cat photos and their album associations."""
import argparse
from contextlib import closing
import csv
import io
import os
from pathlib import Path
import re
import sqlite3
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

from campus_service import CAT_DIR, DB


def safe_name(name):
    clean = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", name).strip(". ")
    return clean[:60] or "未命名"


def csv_file(archive, filename, columns, rows):
    content = io.StringIO(newline="")
    writer = csv.writer(content)
    writer.writerow(columns)
    writer.writerows(rows)
    archive.writestr(filename, content.getvalue().encode("utf-8-sig"))


def spreadsheet_text(value):
    if value.startswith(("=", "+", "-", "@", "\t", "\r", "\n")):
        return "'" + value
    return value


def export_photos(database_path, media_root, output):
    database_path = Path(database_path).resolve(strict=True)
    media_root = Path(media_root).resolve(strict=True)
    output = Path(output).absolute()
    if output.exists():
        raise FileExistsError(f"Output already exists: {output}")
    photos = {}
    with closing(sqlite3.connect(database_path.as_uri() + "?mode=ro", uri=True)) as db:
        for photo_id, source, unknown, cat_id, name in db.execute(
                "SELECT p.photo_id,p.original_path,p.unknown_cats,m.cat_id,c.name "
                "FROM cat_gallery_members m JOIN cat_photos p USING(photo_id) JOIN cats c ON c.cat_id=m.cat_id "
                "ORDER BY p.photo_id,m.cat_id"):
            photos.setdefault(photo_id, (source, bool(unknown), []))[2].append((cat_id, name))

    records = []
    relations = []
    with TemporaryDirectory(prefix=".cat-export-", dir=output.parent) as temp:
        partial = Path(temp) / "photos.zip"
        with ZipFile(partial, "w", compression=ZIP_DEFLATED, compresslevel=2) as archive:
            for category in ("单猫", "多猫", "待确认"):
                archive.mkdir(category + "/")
            for photo_id, (source, unknown, cats) in photos.items():
                original = Path(source).resolve()
                if not original.is_relative_to(media_root) or not original.is_file():
                    raise ValueError(f"Photo {photo_id} has no readable original inside the media root")
                if not re.fullmatch(r"[a-f0-9]{32}", photo_id):
                    raise ValueError("Invalid photo ID")
                suffix = original.suffix.lower()
                if suffix not in (".jpg", ".jpeg", ".png", ".webp"):
                    suffix = ".jpg"
                if len(cats) > 1:
                    directory = "多猫"
                elif unknown:
                    directory = "待确认"
                else:
                    cat_id, name = cats[0]
                    directory = f"单猫/{safe_name(name)}-{safe_name(cat_id)}"
                relative = f"{directory}/{photo_id}{suffix}"
                archive.write(original, relative)
                records.append((photo_id, relative, len(cats), int(unknown)))
                if len(cats) > 1 or unknown:
                    for cat_id, name in cats:
                        relations.append((photo_id, relative, cat_id, spreadsheet_text(name), int(unknown)))
            csv_file(archive, "照片清单.csv", ("photo_id", "file", "confirmed_count", "unknown_cats"), records)
            csv_file(archive, "多猫关系.csv", ("photo_id", "file", "cat_id", "cat_name", "unknown_cats"), relations)
        # Link only the complete archive into place. Fail if the destination was created meanwhile.
        os.link(partial, output)
    return len(records), len(relations)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="New ZIP file")
    parser.add_argument("--db", type=Path, default=DB)
    parser.add_argument("--media-root", type=Path, default=CAT_DIR)
    args = parser.parse_args()
    total, relations = export_photos(args.db, args.media_root, args.output)
    print(f"Exported {total} photos and {relations} group association rows to {args.output}")


if __name__ == "__main__":
    main()
