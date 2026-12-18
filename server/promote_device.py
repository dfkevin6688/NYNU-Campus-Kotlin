#!/usr/bin/env python3
"""Manage 咪咪 device roles from the server only.

Examples:
  python3 promote_device.py list
  python3 promote_device.py promote ABC-234 --role admin
  python3 promote_device.py demote ABC-234
  python3 promote_device.py ban ABC-234
  python3 promote_device.py unban ABC-234
"""
import argparse
import os
import sqlite3
import sys
from datetime import datetime, timedelta, timezone

DB = os.environ.get("NYNU_DB", "/var/lib/nynu-campus/service.sqlite3")
BEIJING = timezone(timedelta(hours=8))
ROLES = ("user", "reviewer", "admin")


def now():
    return datetime.now(BEIJING).isoformat(timespec="seconds")


def open_db():
    if not os.path.exists(DB):
        raise SystemExit("database not found: " + DB)
    conn = sqlite3.connect(DB, timeout=10)
    conn.row_factory = sqlite3.Row
    return conn


def find(conn, code):
    return conn.execute(
        "SELECT device_hash,device_code,role,status,first_seen,last_seen "
        "FROM devices WHERE device_code=? OR device_hash=?", (code, code)
    ).fetchone()


def main():
    parser = argparse.ArgumentParser(description="Manage 咪咪 device roles")
    sub = parser.add_subparsers(dest="command")
    sub.add_parser("list")
    for name in ("promote", "demote", "ban", "unban"):
        p = sub.add_parser(name)
        p.add_argument("device")
        if name == "promote":
            p.add_argument("--role", choices=ROLES, default="admin")
    args = parser.parse_args()
    if not args.command:
        parser.print_help()
        return

    conn = open_db()
    try:
        if args.command == "list":
            rows = conn.execute(
                "SELECT device_code,role,status,first_seen,last_seen FROM devices "
                "ORDER BY first_seen DESC LIMIT 200"
            ).fetchall()
            for row in rows:
                print("\t".join(str(row[key]) for key in row.keys()))
            return

        row = find(conn, args.device)
        if not row:
            raise SystemExit("device not found")
        if args.command == "promote":
            role = args.role
            conn.execute("UPDATE devices SET role=?,last_seen=? WHERE device_hash=?",
                         (role, now(), row["device_hash"]))
        elif args.command == "demote":
            if row["role"] == "admin":
                admins = conn.execute(
                    "SELECT COUNT(*) FROM devices WHERE role='admin' AND status='active'"
                ).fetchone()[0]
                if admins <= 1:
                    raise SystemExit("cannot remove the last admin")
            conn.execute("UPDATE devices SET role='user',last_seen=? WHERE device_hash=?",
                         (now(), row["device_hash"]))
        elif args.command == "ban":
            conn.execute("UPDATE devices SET status='blocked',last_seen=? WHERE device_hash=?",
                         (now(), row["device_hash"]))
        elif args.command == "unban":
            conn.execute("UPDATE devices SET status='active',last_seen=? WHERE device_hash=?",
                         (now(), row["device_hash"]))
        conn.commit()
        print("ok", row["device_code"], args.command)
    finally:
        conn.close()


if __name__ == "__main__":
    main()
