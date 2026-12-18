"""Offline verifier/optional reproducible source ZIP. Does not contact or deploy any service."""
from pathlib import Path
import argparse
import hashlib
import json
import zipfile

ROOT = Path(__file__).resolve().parent
NAMES = ("campus_service.py", "migrate.py", "mimi_identity_migration.py", "mimi_native_api.py", "wsgi.py")


def verified():
    pins = json.loads((ROOT / "mimi-backend.lock.json").read_text(encoding="utf-8"))["files"]
    if set(pins) != set(NAMES):
        raise ValueError("unexpected runtime file list")
    source = {}
    for name in NAMES:
        source[name] = (ROOT / name).read_bytes()
        if hashlib.sha256(source[name]).hexdigest() != pins[name]:
            raise ValueError("runtime source hash mismatch: " + name)
        compile(source[name], name, "exec")
    return source


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="optional new ZIP path; will not overwrite")
    args = parser.parse_args()
    source = verified()
    if args.output:
        with zipfile.ZipFile(args.output, "x") as archive:
            for name, data in source.items():
                entry = zipfile.ZipInfo(name, (2000, 1, 1, 0, 0, 0))
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                archive.writestr(entry, data)
    print(f"PASS: {len(source)} pinned runtime files; syntax and hashes match.")
