"""Optional statistics, assessment feedback and app suggestions service. Bind only behind your HTTPS proxy."""
import base64
from collections import OrderedDict
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from html import escape
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, HTTPServer
import hashlib
import io
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import sys
from socketserver import ThreadingMixIn
import threading
import time
from urllib.parse import parse_qs, urlsplit
from uuid import UUID

import mimi_identity_migration as identity
import mimi_native_api

DB = os.environ.get("NYNU_DB", "nynu-service.sqlite3")
ADMIN = os.environ.get("NYNU_ADMIN_PASSWORD", "")
RELEASE = Path(os.environ.get("NYNU_UPDATE_MANIFEST", "update.json"))
KOTLIN_RELEASE = Path(os.environ.get("NYNU_KOTLIN_UPDATE_MANIFEST", "update-kotlin.json"))
CAT_DIR = Path(os.environ.get("NYNU_CAT_DIR", "/var/lib/nynu-campus/cats"))
MEDIA_PREFIX = os.environ.get("NYNU_MEDIA_PREFIX", "/nynu/media").rstrip("/")
RATE_LIMIT_DISABLED = os.environ.get("NYNU_RATE_LIMIT_DISABLED", "0") == "1"
_PUBLIC_ORIGIN = urlsplit(os.environ.get("NYNU_ORIGIN", ""))
MEDIA_BASE = ("%s://%s%s" % (_PUBLIC_ORIGIN.scheme, _PUBLIC_ORIGIN.netloc, MEDIA_PREFIX)
              if _PUBLIC_ORIGIN.scheme and _PUBLIC_ORIGIN.netloc else MEDIA_PREFIX)
DEFAULT_CSP = "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; img-src data:"
BEIJING = timezone(timedelta(hours=8))
MODULES = frozenset({"home", "grid", "tasks", "profile", "grades", "exams", "power", "library",
                     "water", "ujing", "trajectory", "curriculum", "classroom", "ac", "cats", "sportsGrades"})
ENDPOINTS = frozenset({"account", "grades", "chaoxing", "school-cookie", "learning-cookie"})
COUNTS = {"open": {"app"}, "module": MODULES, "login_ok": ENDPOINTS,
          "login_fail": ENDPOINTS, "sync_ok": ENDPOINTS, "sync_fail": ENDPOINTS}
COURSE = re.compile(r"[A-Za-z0-9_-]{1,64}")
TERM = re.compile(r"20\d{2}-[12]")
VERSION = re.compile(r"\d+(?:\.\d+){1,3}(?:-[0-9A-Za-z.]{1,32})?")
CLIENT_PACKAGE = re.compile(r"[A-Za-z][A-Za-z0-9_.]{0,119}")
CLIENT_CHANNEL = re.compile(r"[A-Za-z0-9_-]{0,32}")


def client_metadata(headers):
    """Read the client-reported application id and channel; never trust them for auth."""
    package = (headers.get("X-NYNU-Package", "") or "").strip() if headers else ""
    channel = (headers.get("X-NYNU-Channel", "") or "").strip() if headers else ""
    return (package if CLIENT_PACKAGE.fullmatch(package) else "",
            channel if CLIENT_CHANNEL.fullmatch(channel) else "")
SUGGESTION_TYPES = {"feature": "新增功能", "improvement": "改进建议", "issue": "问题反馈"}
SCHEMA = """
CREATE TABLE IF NOT EXISTS suggestions (
    id TEXT PRIMARY KEY, received TEXT NOT NULL, category TEXT NOT NULL, message TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS batches (
    id TEXT PRIMARY KEY, received TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS activity (
    day TEXT NOT NULL, install TEXT NOT NULL, version TEXT NOT NULL,
    event TEXT NOT NULL, target TEXT NOT NULL, n INTEGER NOT NULL,
    client TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (day, install, version, event, target)
);
CREATE TABLE IF NOT EXISTS feedback (
    id INTEGER PRIMARY KEY, term TEXT NOT NULL, course TEXT NOT NULL, method TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    UNIQUE(term,course,method)
);
CREATE TABLE IF NOT EXISTS error_reports (
    id INTEGER PRIMARY KEY,
    received TEXT NOT NULL,
    version TEXT NOT NULL,
    version_code INTEGER NOT NULL,
    device TEXT NOT NULL,
    kind TEXT NOT NULL,
    phase TEXT NOT NULL,
    code TEXT NOT NULL,
    message TEXT NOT NULL,
    detail TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS error_reports_received ON error_reports(received);
CREATE INDEX IF NOT EXISTS error_reports_kind ON error_reports(kind);
CREATE TABLE IF NOT EXISTS rules (
    term TEXT NOT NULL, course TEXT NOT NULL, method TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    PRIMARY KEY(term,course)
);
CREATE TABLE IF NOT EXISTS devices (
    device_hash TEXT PRIMARY KEY,
    device_code TEXT UNIQUE NOT NULL,
    role TEXT NOT NULL DEFAULT 'user',
    status TEXT NOT NULL DEFAULT 'active',
    first_seen TEXT NOT NULL,
    last_seen TEXT NOT NULL,
    client_package TEXT NOT NULL DEFAULT '',
    client_channel TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS cats (
    cat_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TEXT NOT NULL,
    cover_path TEXT
);
CREATE TABLE IF NOT EXISTS cat_photos (
    photo_id TEXT PRIMARY KEY,
    cat_id TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    original_path TEXT NOT NULL,
    thumb_path TEXT NOT NULL,
    preview_path TEXT,
    caption TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TEXT NOT NULL,
    reviewed_at TEXT
);
CREATE TABLE IF NOT EXISTS cat_photo_likes (
    photo_id TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY(photo_id, device_hash)
);
CREATE TABLE IF NOT EXISTS cat_votes (
    day TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    cat_id TEXT NOT NULL,
    votes INTEGER NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY(day, device_hash, cat_id)
);
CREATE TABLE IF NOT EXISTS review_tasks (
    task_id TEXT PRIMARY KEY,
    target_type TEXT NOT NULL,
    target_id TEXT NOT NULL,
    claimed_cat_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending',
    votes_for INTEGER NOT NULL DEFAULT 0,
    votes_against INTEGER NOT NULL DEFAULT 0,
    votes_skip INTEGER NOT NULL DEFAULT 0,
    quorum INTEGER NOT NULL DEFAULT 5,
    created_at TEXT NOT NULL,
    decided_at TEXT
);
CREATE TABLE IF NOT EXISTS review_votes (
    task_id TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    vote TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY(task_id, device_hash)
);
CREATE TABLE IF NOT EXISTS cat_notes (
    cat_id TEXT PRIMARY KEY,
    text TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    updated_by TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS media_cleanup (
    path TEXT PRIMARY KEY, photo_id TEXT NOT NULL, stamp TEXT NOT NULL, next_try INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS note_review_basis (
    task_id TEXT PRIMARY KEY, basis TEXT NOT NULL, recheck INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS cat_note_revisions (
    revision_id TEXT PRIMARY KEY,
    cat_id TEXT NOT NULL,
    text TEXT NOT NULL,
    device_hash TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TEXT NOT NULL,
    reviewed_at TEXT
);
CREATE TABLE IF NOT EXISTS appeals (
    appeal_id TEXT PRIMARY KEY,
    target_type TEXT NOT NULL,
    target_id TEXT NOT NULL,
    reason_type TEXT NOT NULL,
    detail TEXT NOT NULL DEFAULT '',
    contact TEXT NOT NULL DEFAULT '',
    suggest_name TEXT NOT NULL DEFAULT '',
    suggest_status TEXT NOT NULL DEFAULT '',
    device_hash TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TEXT NOT NULL,
    resolved_at TEXT
);
CREATE TABLE IF NOT EXISTS cat_change_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    cat_id TEXT NOT NULL,
    field TEXT NOT NULL,
    old_value TEXT NOT NULL DEFAULT '',
    new_value TEXT NOT NULL DEFAULT '',
    source TEXT NOT NULL DEFAULT '',
    actor TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL
);
""" + identity.SCHEMA


class ThreadingHTTPServer(ThreadingMixIn, HTTPServer):
    daemon_threads = True
    request_queue_size = 128


class CampusConnection(sqlite3.Connection):
    cleanup_after_commit = False


@contextmanager
def database():
    conn = sqlite3.connect(DB, timeout=8, factory=CampusConnection)
    try:
        conn.execute("PRAGMA busy_timeout=5000")
        conn.execute("PRAGMA journal_mode=WAL")
        conn.execute("PRAGMA synchronous=NORMAL")
        with conn:
            yield conn
        if conn.cleanup_after_commit:  # Never called on rollback or failed commit.
            try:
                drain_media_cleanup(conn)
            except (OSError, sqlite3.Error):
                schedule_media_cleanup()
    finally:
        conn.close()


def matches(pattern, value):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def is_uuid(value):
    if not isinstance(value, str) or len(value) != 36:
        return False
    try:
        return str(UUID(value, version=None)) == value and UUID(value).version == 4
    except ValueError:
        return False


def today():
    return datetime.now(BEIJING).date()


def parse_day(value):
    if isinstance(value, str) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
        return datetime.strptime(value, "%Y-%m-%d").date()
    raise ValueError("date")


def version_key(value):
    """Sort semantic-ish app versions numerically, newest first."""
    core = str(value).split("-", 1)[0]
    return tuple(int(part) if part.isdigit() else 0 for part in re.split(r"[._]", core))


def purge_beta_versions(db):
    # Beta builds are internal test traffic and must not affect public statistics.
    db.execute("DELETE FROM activity WHERE lower(version) LIKE '%beta%'")


def saved_admin_range(cookie_header):
    if not cookie_header:
        return None
    jar = SimpleCookie()
    try:
        jar.load(cookie_header)
    except Exception:
        return None
    morsel = jar.get("nynu_admin_range")
    if morsel is None:
        return None
    found = re.fullmatch(r"(\d{4}-\d{2}-\d{2})_(\d{4}-\d{2}-\d{2})", morsel.value)
    if not found:
        return None
    try:
        start, end = parse_day(found.group(1)), parse_day(found.group(2))
    except ValueError:
        return None
    if not start <= end <= today() or end - start > timedelta(days=365):
        return None
    return start, end


def stats(db, data, client=""):
    if not isinstance(data, dict) or data.keys() != {"batch", "install", "version", "events"}:
        raise ValueError("format")
    if not is_uuid(data["batch"]) or not matches(VERSION, data["version"]):
        raise ValueError("format")
    install = data["install"]
    if not isinstance(install, str) or not (is_uuid(install) or re.fullmatch(r"bind-[a-f0-9]{64}", install)):
        raise ValueError("format")
    events = data["events"]
    if not isinstance(events, list) or not 1 <= len(events) <= 150:
        raise ValueError("events")
    end = today()
    rows = []
    for event in events:
        if not isinstance(event, dict) or event.keys() != {"day", "event", "target", "n"}:
            raise ValueError("event")
        stamp = parse_day(event["day"])
        kind, target, n = event["event"], event["target"], event["n"]
        if not isinstance(kind, str) or not isinstance(target, str) or target not in COUNTS.get(kind, ()):
            raise ValueError("event")
        if not end - timedelta(days=31) <= stamp <= end or type(n) is not int or not 1 <= n <= 500:
            raise ValueError("count")
        if kind == "module" and target == "sportsGrades":
            continue  # Ignore a retired module without rejecting batches from old clients.
        rows.append((stamp.isoformat(), data["install"], data["version"], kind, target, n))
    client = "kotlin" if client == "kotlin" else ""
    db.execute("DELETE FROM batches WHERE received < ?", ((end - timedelta(days=33)).isoformat(),))
    inserted = db.execute("INSERT OR IGNORE INTO batches VALUES (?,?)", (data["batch"], end.isoformat())).rowcount
    if inserted:
        db.executemany("INSERT OR IGNORE INTO activity(day,install,version,event,target,n,client) VALUES (?,?,?,?,?,0,?)",
                       ((*row[:5], client) for row in rows))
        db.executemany("""UPDATE activity SET n = n + ?,
            client = CASE WHEN ? <> '' THEN ? ELSE client END WHERE day = ? AND install = ?
            AND version = ? AND event = ? AND target = ?""",
                       ((row[-1], client, client, *row[:5]) for row in rows))
    return {"accepted": True, "duplicate": not bool(inserted)}


def report(db, start, end):
    if not start <= end <= today() or end - start > timedelta(days=365):
        raise ValueError("range")
    bounds = (str(start), str(end))
    installs = db.execute("SELECT COUNT(DISTINCT install) FROM activity").fetchone()[0]
    active = []
    for days in (1, 7, 30):
        active.append(db.execute("SELECT COUNT(DISTINCT install) FROM activity WHERE day BETWEEN ? AND ?",
                                 (str(end - timedelta(days=days - 1)), str(end))).fetchone()[0])
    trend = db.execute("""SELECT day, COUNT(DISTINCT install), SUM(CASE WHEN event = 'open' THEN n ELSE 0 END)
           FROM activity WHERE day BETWEEN ? AND ? GROUP BY day ORDER BY day""", bounds).fetchall()
    counts = db.execute("""SELECT event,target,SUM(n) FROM activity WHERE day BETWEEN ? AND ?
           GROUP BY event,target ORDER BY event,SUM(n) DESC""", bounds).fetchall()
    # The legacy WebView line also used bind- install tokens, so token format cannot identify the
    # client. New /v1/stats batches carry the real family (X-NYNU-Package); old rows are Java
    # (0.1–0.6.x), while no-header 0.7.x pre-release rows were the old Kotlin line.
    records = db.execute("SELECT DISTINCT version, client, install FROM activity WHERE day BETWEEN ? AND ?", bounds).fetchall()
    grouped = {}
    for version, client, install in records:
        if "beta" in version.lower(): continue
        family = "kotlin" if client == "kotlin" or (not client and version_key(version) >= version_key("0.7.0")) else "java"
        grouped.setdefault((version, family), set()).add(install)
    versions = [(version, family, len(installs)) for (version, family), installs in grouped.items()]
    versions.sort(key=lambda row: (version_key(row[0]), row[1] == "kotlin"), reverse=True)
    rates = []
    for endpoint in sorted(ENDPOINTS):
        bucket = {kind: n for kind, target, n in counts if target == endpoint}
        success, failed = bucket.get("sync_ok", 0), bucket.get("sync_fail", 0)
        rates.append((endpoint, bucket.get("login_ok", 0), bucket.get("login_fail", 0),
                      success, failed, f"{success / (success + failed):.1%}" if success + failed else "—"))
    return (installs, active, trend, counts, versions, rates)


ADMIN_CSS = """
:root{color-scheme:light;--ink:#172745;--muted:#526581;--line:#e0e8f2;--brand:#2555a4;--wash:#edf4ff;--white:#fff}
*,*::before,*::after{box-sizing:border-box}
body{margin:0;background:#f4f7fb;color:var(--ink);font:15px/1.55 system-ui,"Microsoft YaHei",sans-serif}
.shell{width:min(1160px,100%);margin:0 auto;padding:clamp(16px,4vw,40px)}
.mast{display:flex;align-items:flex-end;justify-content:space-between;flex-wrap:wrap;gap:12px;margin-bottom:20px}
.eyebrow{color:var(--brand);font-size:13px;font-weight:750;margin:0 0 4px}
h1{font-size:clamp(26px,5vw,38px);line-height:1.15;letter-spacing:-.02em;margin:0}
h2{font-size:18px;margin:0 0 12px}
.sub{color:var(--muted);font-size:13px;margin:8px 0 0}
.card,.metric{background:var(--white);border:1px solid var(--line);border-radius:16px;padding:16px;min-width:0}
.filters{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr) auto;gap:10px;align-items:end;margin-bottom:14px}
label{display:grid;gap:5px;min-width:0;color:var(--muted);font-size:13px;font-weight:650}
input,button,.button{font:inherit;min-width:0}
input[type=date]{width:100%;min-height:44px;border:1px solid #c7d4e6;border-radius:9px;padding:6px 8px;background:#fff;color:var(--ink)}
button,.button{display:inline-flex;align-items:center;justify-content:center;min-height:44px;padding:7px 14px;border-radius:9px;border:1px solid transparent;font-weight:650;text-decoration:none;cursor:pointer;white-space:nowrap}
button{background:var(--brand);color:white}
.button,.quiet{background:var(--wash);color:var(--brand);border-color:#d9e6fa}
:focus-visible{outline:2px solid var(--brand);outline-offset:2px}
.metrics{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px;margin:0 0 6px}
.metric:first-child{background:var(--wash);border-color:#dce8fa}
.metric dt{font-size:13px;color:var(--muted);font-weight:650}
.metric dd{font-size:clamp(22px,5vw,32px);font-weight:750;margin:2px 0 0;line-height:1.2;font-variant-numeric:tabular-nums;overflow-wrap:anywhere}
.footnote{margin:7px 0 16px}
.panels{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px}
.wide{grid-column:1/-1}
.table-scroll{overflow:auto;max-width:100%}
table{border-collapse:collapse;width:100%;text-align:left;font-variant-numeric:tabular-nums}
th,td{padding:9px 6px;border-bottom:1px solid var(--line)}
th{color:var(--muted);font-size:12px;white-space:nowrap;background:#f4f7fc}
td{overflow-wrap:anywhere}
tbody tr:last-child td{border-bottom:0}
th:not(:first-child),td:not(:first-child){text-align:right}
.rate-table table{min-width:475px}
.rank{list-style:none;padding:0;margin:0;display:grid;gap:10px}
.rank li>div,.review-row{display:flex;align-items:center;justify-content:space-between;gap:10px}
.rank strong{font-variant-numeric:tabular-nums}
progress{width:100%;height:7px;display:block;margin-top:5px;border:0;border-radius:10px;background:#eaf0fa;accent-color:#6b92d1}
progress::-webkit-progress-bar{background:#eaf0fa;border-radius:10px}
progress::-webkit-progress-value{background:#6b92d1;border-radius:10px}
progress::-moz-progress-bar{background:#6b92d1;border-radius:10px}
.empty{padding:12px;margin:0;border-radius:10px;background:#f4f7fc;color:var(--muted);font-size:13px}
.review-row{padding:8px 0;border-bottom:1px solid var(--line);flex-wrap:wrap}
.review-row>span{overflow-wrap:anywhere}
.actions{display:flex;gap:6px}
.section-head{display:flex;align-items:flex-start;justify-content:space-between;gap:10px;margin-bottom:8px;flex-wrap:wrap}
.section-head h2{margin:0}
.top-action{align-self:flex-start}
.chips{display:flex;flex-wrap:wrap;gap:7px;margin-bottom:10px}
.chip{padding:6px 11px;border-radius:999px;border:1px solid #d9e6fa;background:#fff;color:var(--brand);text-decoration:none;font-size:13px;font-weight:650}
.chip.active{background:var(--brand);border-color:var(--brand);color:#fff}
.course-list{display:grid;gap:8px}
.course-item{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:10px 12px;border:1px solid var(--line);border-radius:12px;background:#fbfdff;flex-wrap:wrap}
.course-item.pending{border-left:4px solid #d28a2e;background:#fffaf1}
.course-meta{display:grid;gap:2px;min-width:0}
.course-meta strong{font-size:15px;overflow-wrap:anywhere}
.course-meta small{color:var(--muted);font-size:12px;overflow-wrap:anywhere}
.badge{justify-self:start;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:750}
.badge.pending{background:#fff0d8;color:#965b0a}
.badge.approved{background:#e8f5eb;color:#24713b}
@media(max-width:680px){.metrics{grid-template-columns:repeat(2,minmax(0,1fr))}.panels{grid-template-columns:minmax(0,1fr)}.filters{grid-template-columns:repeat(2,minmax(0,1fr))}.filters button{grid-column:1/-1}.card,.metric{padding:13px}}
@media(max-width:350px){.filters{grid-template-columns:minmax(0,1fr)}}

:root{--ink:#1b2941;--muted:#526078;--line:#e1e7f0;--brand:#254c96;--wash:#edf3ff}
body{background:#f4f6fa}
.admin-frame{width:min(1440px,100%);margin:auto;display:grid;grid-template-columns:208px minmax(0,1fr);align-items:start}
.shell{width:100%;padding:28px clamp(16px,3vw,36px) 40px}
.sidebar{padding:26px 14px 20px 20px;position:sticky;top:0}
.brand-lockup{display:flex;align-items:center;gap:10px;text-decoration:none;color:var(--ink);font-weight:800;margin:0 0 25px;padding:0 5px;line-height:1.2}
.brand-lockup small{display:block;font-size:12px;color:var(--muted);font-weight:600;margin-top:5px}
.brand-mark{inline-size:37px;block-size:37px;border-radius:11px;background:#244988;color:white;display:grid;place-items:center;font-size:17px}
.nav-group{display:grid;gap:3px;margin-top:13px}
.nav-group h2{font-size:11px;color:var(--muted);letter-spacing:.08em;margin:0 0 4px;padding:0 9px}
.nav-link{color:var(--ink);text-decoration:none;border-radius:9px;display:flex;align-items:center;min-height:38px;padding:5px 9px;font-size:14px}
.nav-link:hover{background:#e9eef7}.nav-link[aria-current=page]{color:var(--brand);background:#e7eeff;font-weight:750}
.mast{margin-bottom:18px}.eyebrow{font-size:11px;letter-spacing:.1em}
.card,.metric{border-radius:14px;box-shadow:0 2px 6px #20365907}
.queue{margin-bottom:20px}.queue h2{margin-bottom:3px}
.queue-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px;margin-top:12px}
.queue-link{display:grid;grid-template-columns:1fr auto;align-items:center;gap:6px;padding:10px 12px;min-height:52px;border:1px solid var(--line);border-radius:10px;background:#fafbfe;color:var(--ink);font-size:14px;font-weight:700;text-decoration:none}
.queue-link:hover{background:var(--wash);border-color:#bfd1f2}.queue-link span{font-size:12px;color:var(--muted);font-weight:600}
.queue-link b{min-width:27px;text-align:center;border-radius:8px;padding:2px 6px;background:#eef1f6;color:#495a71;font-size:15px;font-variant-numeric:tabular-nums}
.queue-link b.has-work{background:#fff0d8;color:#8b4b05}
.stats-head{margin-bottom:10px}.stats-head h2{margin:0}
.filters{grid-template-columns:repeat(2,minmax(0,1fr)) auto;margin-bottom:12px}
.metric{padding:14px}.metric dd{margin-top:5px}.metric:first-child{background:#eef4ff}
section.card h2{margin-bottom:6px}section.card .sub{margin:4px 0 12px}
.table-scroll:focus-visible{outline-offset:0}.table-scroll table{min-width:100%}
th,td{padding:10px 9px;text-align:left!important;vertical-align:top}
tbody tr:nth-child(even){background:#fafbfe}.actions{flex-wrap:wrap}
/* Feedback is a list so long content cannot squeeze metadata into narrow columns. */
.feedback-list{list-style:none;margin:0;padding:0}
.feedback-entry{display:grid;grid-template-columns:minmax(11rem,auto) auto minmax(0,1fr);align-items:baseline;gap:8px 14px;padding:9px 0;border-top:1px solid var(--line);min-width:0}
.feedback-entry time{font-size:12px;color:var(--muted);font-variant-numeric:tabular-nums}
.feedback-kind{justify-self:start;background:var(--wash);color:var(--brand);border-radius:7px;padding:2px 7px;font-weight:700;font-size:12px;white-space:nowrap}
.feedback-message{margin:0;min-width:0;white-space:pre-wrap;overflow-wrap:anywhere}
.feedback-list.is-preview .feedback-message{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden}
@media(max-width:860px){
.feedback-entry{grid-template-columns:minmax(0,1fr) auto;gap:5px 8px;padding:8px 0}
.feedback-entry time{font-size:11px}
.feedback-message{grid-column:1/-1}
}

.rate-list,.device-list,.module-tree,.module-children{list-style:none;padding:0;margin:0}
.rate-list,.device-list{display:grid;gap:8px}
.rate-row,.device-row{display:grid;grid-template-columns:minmax(7em,1.1fr) repeat(2,minmax(0,1fr)) minmax(0,auto);gap:8px 14px;align-items:center;padding:10px 12px;border:1px solid var(--line);border-radius:10px;min-width:0}
.rate-row strong,.device-code,.rate-percent{white-space:nowrap}
.rate-row p,.device-row p{margin:0}
.rate-row p,.device-meta{color:var(--muted);font-size:13px}
.rate-percent{background:var(--wash);color:var(--brand);padding:3px 7px;border-radius:7px;font-size:12px;justify-self:start;font-weight:700}
.device-list .device-row{grid-template-columns:minmax(8em,1fr) 1fr 1fr minmax(0,1fr);align-items:start}
.device-code{font:700 15px/1.4 ui-monospace,monospace}
.device-meta strong{color:var(--ink)}.device-meta time{white-space:nowrap}
.device-actions summary{padding:6px 8px;font-size:13px;white-space:nowrap;border:1px solid var(--line);border-radius:8px;background:var(--wash)}
.device-actions form{display:grid;gap:6px;margin-top:6px}
.device-actions select{width:100%;min-width:0;min-height:42px;font:inherit;border:1px solid var(--line);border-radius:8px;background:white;color:var(--ink);padding-inline:6px}
.device-actions button:disabled{background:#dde5f1;color:var(--muted);cursor:default}
.module-tree li{margin:0}
.module-node{display:flex;align-items:center;justify-content:space-between;gap:8px}
.module-node>strong{font-variant-numeric:tabular-nums}
.module-tree>li{border-bottom:1px solid var(--line);padding:6px 0}
.module-tree details summary{padding:4px 0}
.module-tree summary .module-node{display:inline-flex;width:calc(100% - 1.4em);vertical-align:middle}
.module-children{border-left:1px solid #ccd8ec;margin:6px 0 1px 8px;padding-left:13px}
.module-children .module-node{padding:4px 0}
.history-table table{min-width:620px}
.history-table th,.history-table td:first-child,.history-table td:nth-last-child(2){white-space:nowrap}
.history-table small{white-space:normal;overflow-wrap:anywhere}
@media(max-width:860px){
.rate-row{grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:3px 6px;padding:8px 9px}
.rate-row .rate-percent{grid-column:2;grid-row:1;justify-self:end}.rate-row p{font-size:12px}
.device-list .device-row{grid-template-columns:repeat(2,minmax(0,1fr));gap:5px 8px;padding:8px 9px}
.device-ident{grid-column:1;grid-row:1}.device-actions{grid-column:2;grid-row:1;justify-self:end;width:min(100%,10rem)}
.device-actions form{min-width:0}.device-actions select{font-size:12px}
.device-meta time{display:block;font-size:11px}
}

.device-search{display:grid;grid-template-columns:minmax(0,22rem) auto auto;align-items:end;justify-content:start;gap:8px;margin:0 0 12px}
.device-search input{width:100%;min-height:44px;border:1px solid var(--line);border-radius:8px;background:white;color:var(--ink);padding:7px 9px}
@media(max-width:520px){.device-search{grid-template-columns:repeat(2,minmax(0,1fr))}.device-search label{grid-column:1/-1}}
.device-list>[hidden]{display:none}

.compare-panel{margin:10px 0 14px}
.compare-panel h3{margin:0;font-size:14px}
.compare-period{color:var(--muted);margin:4px 0 8px;font-size:12px;overflow-wrap:anywhere}
.compare-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;margin:0}
.compare-card{padding:9px 10px;border-radius:9px;background:#f6f8fc;border:1px solid var(--line);min-width:0}
.compare-card dt,.compare-old{color:var(--muted);font-size:12px}
.compare-card dd{margin:3px 0 0;font-size:13px;font-variant-numeric:tabular-nums;overflow-wrap:anywhere}
.compare-number{font-size:19px;display:inline-block;margin-right:3px}
.compare-tag{display:inline-block;font-weight:700;font-size:12px;color:var(--muted)}
.compare-up{color:#14613e}.compare-down{color:#9e392e}
.chart-scroll{overflow-x:auto;max-width:100%;margin:12px 0 8px}
.chart-grid{height:126px;min-width:100%;display:flex;align-items:end;gap:3px;padding:0 2px;border-bottom:1px solid #c3d3ec;background:repeating-linear-gradient(to top,transparent 0 calc(25% - 1px),#eaf0f8 calc(25% - 1px) 25%)}
.chart-bar{flex:1 0 1px;height:var(--bar);background:#5478c3;border-radius:4px 4px 0 0}
.chart-axis{display:flex;justify-content:space-between;gap:10px;color:var(--muted);font-size:12px;margin:7px 0 12px}
details summary{cursor:pointer;color:var(--brand);font-weight:700;padding:8px 0}
.rank{margin-top:12px}.section-head{align-items:center}
@media(max-width:900px){.admin-frame{grid-template-columns:174px minmax(0,1fr)}.sidebar{padding-left:10px}.shell{padding-inline:16px}}
@media(max-width:720px){.admin-frame{display:block}.sidebar{position:static;padding:13px 14px 8px;background:white;border-bottom:1px solid var(--line)}
.brand-lockup{margin:0 0 8px;padding:0}.brand-lockup small{display:none}.brand-mark{width:30px;height:30px;border-radius:9px}
.admin-nav{display:flex;flex-wrap:wrap;gap:3px 5px;padding:3px 3px 6px}.nav-group{display:contents}
.nav-group h2{display:none}.nav-link{font-size:13px;min-height:34px;padding-inline:8px;white-space:nowrap}.shell{padding:16px 12px 24px}
.filters{grid-template-columns:repeat(2,minmax(0,1fr))}.filters button{grid-column:1/-1}
.queue-grid{gap:6px}.queue-link{font-size:12px;gap:4px;padding-inline:7px}.queue-link b{font-size:13px;min-width:20px;padding-inline:4px}}
@media(max-width:350px){.queue-grid,.filters{grid-template-columns:minmax(0,1fr)}}
"""
MODULE_LABELS = {"home": "今天", "grid": "课表", "tasks": "待办",
                 "profile": "我的", "grades": "成绩", "exams": "考试", "power": "宿舍电量",
                 "library": "图书馆", "water": "喝水", "ujing": "洗衣",
                 "trajectory": "行为轨迹", "curriculum": "培养规划",
                 "classroom": "空教室", "ac": "空调遥控"}
# Group by the primary entry shown in the Android UI, not by a session's navigation path.
MODULE_TREE = (
    ("home", (("power", ()), ("water", ()), ("ujing", ()), ("library", ()),
              ("grades", ()), ("trajectory", ()), ("curriculum", ()),
              ("classroom", ()), ("ac", ()))),
    ("grid", (("exams", ()),)),
    ("tasks", ()), ("cats", ()), ("profile", ()),
)
MODULE_LABELS["cats"] = "咪咪档案"
ENDPOINT_LABELS = {"account": "教务账号", "grades": "成绩",
                   "chaoxing": "学习通", "school-cookie": "教务会话",
                   "learning-cookie": "学习通会话"}


def table(headers, rows, *, label=""):
    def render(values, tag):
        attr = ' scope="col"' if tag == "th" else ""
        return "<tr>" + "".join(f"<{tag}{attr}>{escape(str(value))}</{tag}>" for value in values) + "</tr>"

    body = "".join(render(row, "td") for row in rows)
    if not body:
        return '<p class="empty">所选范围内暂无数据</p>'
    return (f'<div class="table-scroll" tabindex="0" role="region" aria-label="{escape(label)}">'
            "<table><thead>" + render(headers, "th") + "</thead><tbody>" + body + "</tbody></table></div>")


def suggestion_owner(token):
    if not isinstance(token, str) or not matches(re.compile(r"[A-Za-z0-9_-]{16,128}"), token):
        raise ValueError("device")
    return device_hash(token)


SUGGESTION_IMAGE_PREFIX = "data:image/jpeg;base64,"
SUGGESTION_MAX_IMAGES = 5


def suggestion_image(value):
    if (not isinstance(value, str) or not value.startswith(SUGGESTION_IMAGE_PREFIX)
            or len(value) > 700_000):
        raise ValueError("image")
    try:
        raw = base64.b64decode(value.split(",", 1)[1], validate=True)
    except Exception:
        raise ValueError("image") from None
    if not 200 <= len(raw) <= 512 * 1024:
        raise ValueError("image")
    return value


def suggestion_images(raw):
    """Stored `image` column → ordered image list (legacy single data URL or a JSON list, max 5)."""
    if not raw or not isinstance(raw, str):
        return []
    if raw.startswith("["):
        try:
            values = json.loads(raw)
        except Exception:
            return []
        if (isinstance(values, list) and len(values) <= SUGGESTION_MAX_IMAGES
                and all(isinstance(v, str) and v.startswith(SUGGESTION_IMAGE_PREFIX) for v in values)):
            return values
        return []
    return [raw]


def save_suggestion(db, data):
    base = {"id", "category", "message", "token"}
    if (not isinstance(data, dict) or not base <= data.keys()
            or data.keys() - base - {"image", "images"} or ("image" in data and "images" in data)):
        raise ValueError("format")
    key, category, message = data["id"], data["category"], data["message"]
    if not is_uuid(key) or not isinstance(category, str) or category not in SUGGESTION_TYPES:
        raise ValueError("category")
    if not isinstance(message, str) or not 1 <= len(message.strip()) <= 500:
        raise ValueError("message")
    if "images" in data:
        values = data.get("images")
        if not isinstance(values, list) or len(values) > SUGGESTION_MAX_IMAGES:
            raise ValueError("image")
        images = [suggestion_image(value) for value in values]
        image = json.dumps(images, ensure_ascii=False) if images else ""
    else:
        single = data.get("image", "")
        image = suggestion_image(single) if single else ""
    owner = suggestion_owner(data["token"])
    identity.lock_write(db, owner)
    message = message.strip().replace("\r\n", "\n").replace("\r", "\n")
    db.execute("INSERT OR IGNORE INTO suggestions(id,received,category,message,device_hash,image) VALUES (?,?,?,?,?,?)",
               (key, iso_now(), category, message, owner, image))
    if db.execute("SELECT category,message,device_hash,image FROM suggestions WHERE id=?", (key,)).fetchone() != (category, message, owner, image):
        raise ValueError("submission id already used")


def cancel_suggestion(db, data):
    if not isinstance(data, dict) or data.keys() != {"id", "token"} or not is_uuid(data.get("id")):
        raise ValueError("format")
    owner = suggestion_owner(data["token"])
    identity.lock_write(db, owner)
    row = db.execute("SELECT status FROM suggestions WHERE id=? AND device_hash=?",
                     (data["id"], owner)).fetchone()
    if not row or row[0] not in ("pending", "cancelled"):
        raise ValueError("suggestion unavailable")
    if row[0] == "pending":
        db.execute("UPDATE suggestions SET status='cancelled', message='', image='' WHERE id=?",
                   (data["id"],))
    return {"accepted": True}


ADMIN_NAV = (
    ("数据", (("", "使用概览"),)),
    ("运营", (("feedback", "进度反馈"), ("courses", "课程反馈与规则"),
              ("devices", "设备与权限"), ("errors", "错误报告"))),
    ("咪咪档案", (("reviews", "公审历史"), ("appeals", "纠错记录"),
                  ("changes", "变更记录"))),
)


def admin_document(title, subtitle, body, *, back=False):
    root = "../admin" if back else "admin"
    groups = []
    for group, entries in ADMIN_NAV:
        links = []
        for route, label in entries:
            href = f"{root}/{route}" if route else root
            current = ' aria-current="page"' if label == title else ""
            links.append(f'<a class="nav-link" href="{href}"{current}>{escape(label)}</a>')
        groups.append(f'<div class="nav-group"><h2>{escape(group)}</h2>{"".join(links)}</div>')
    return f"""<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{escape(title)} · 南师一览管理</title><style>{ADMIN_CSS}</style></head><body>
<div class="admin-frame"><aside class="sidebar">
<a class="brand-lockup" href="{root}"><span class="brand-mark" aria-hidden="true">南</span>
<span>南师一览<small>管理后台</small></span></a>
<nav class="admin-nav" aria-label="管理页面">{"".join(groups)}</nav></aside>
<main class="shell"><header class="mast"><div><p class="eyebrow">管理工作台</p>
<h1>{escape(title)}</h1><p class="sub">{escape(subtitle)}</p></div></header>
{body}</main></div></body></html>"""


def section_head(title, subtitle, href, label):
    return (f'<div class="section-head"><div><h2>{escape(title)}</h2>'
            f'<p class="sub">{escape(subtitle)}</p></div>'
            f'<a class="button" href="{escape(href)}">{escape(label)}</a></div>')


def course_pending_item(key, term, course, method, name=""):
    label = (name or "").strip() or course
    extra = f" · 代码 {escape(course)}" if label != course else ""
    return f"""<div class="course-item pending">
<div class="course-meta"><span class="badge pending">待审核</span><strong>{escape(label)}</strong>
<small>{escape(term)} · {escape(method)}{extra}</small></div>
<form method="post" action="../admin/review" class="actions"><input type="hidden" name="id" value="{key}">
<input type="hidden" name="next" value="courses">
<button name="decision" value="approve">通过</button>
<button class="quiet" name="decision" value="reject">驳回</button></form></div>"""


def course_rule_item(term, course, method, name=""):
    label = (name or "").strip() or course
    extra = f" · 代码 {escape(course)}" if label != course else ""
    return f"""<div class="course-item">
<div class="course-meta"><span class="badge approved">已通过</span><strong>{escape(label)}</strong>
<small>{escape(term)} · {escape(method)}{extra}</small></div></div>"""


def course_list(pending, rules):
    items = [course_pending_item(*row) for row in pending]
    items += [course_rule_item(*row) for row in rules]
    return f'<div class="course-list">{"".join(items)}</div>' if items else '<p class="empty">暂无课程反馈或规则</p>'


def feedback_list(rows, *, preview=False):
    entries = "".join(
        f'<li class="feedback-entry"><time>{escape(received)}</time>'
        f'<span class="feedback-kind">{escape(category)}</span>'
        f'<p class="feedback-message">{escape(message)}</p>'
        + "".join(
            f'<img class="feedback-image" src="{escape(image)}" alt="反馈图片" loading="lazy" '
            'style="max-width:320px;max-height:320px;border-radius:8px;margin:4px 6px 0 0">'
            for image in suggestion_images(image)
        )
        + '</li>'
        for received, category, message, image in rows
    )
    if not entries:
        return '<p class="empty">暂无反馈</p>'
    mode = " is-preview" if preview else ""
    return f'<ul class="feedback-list{mode}" aria-label="应用功能反馈">{entries}</ul>'


def save_error_report(db, data):
    """Store one client error report; the caller only sends it after user consent."""
    if not isinstance(data, dict):
        raise ValueError("format")

    def text(key, limit):
        value = data.get(key, "")
        if not isinstance(value, str):
            return ""
        cleaned = re.sub(r"[^0-9A-Za-z\u4e00-\u9fa5 .:/_\-()\[\]#,=&?%+!]", "", value)
        return cleaned[:limit]

    version = text("version", 24)
    kind = text("kind", 24)
    phase = text("phase", 32)
    code = text("code", 40)
    message = text("message", 240)
    detail = data.get("detail")
    detail_text = json.dumps(detail, ensure_ascii=False)[:6000] if isinstance(detail, (dict, list)) else "{}"
    raw_device = text("device", 80)
    device = hashlib.sha256(("error:" + (raw_device or "unknown")).encode()).hexdigest()[:16]
    try:
        version_code = int(data.get("version_code") or 0)
    except (TypeError, ValueError):
        version_code = 0
    if not kind or not message:
        raise ValueError("missing")
    hour = iso_now()[:13]
    used = db.execute("SELECT COUNT(*) FROM error_reports WHERE device=? AND substr(received,1,13)=?",
                      (device, hour)).fetchone()[0]
    if used >= 5:
        return {"accepted": False, "reason": "rate"}
    db.execute("INSERT INTO error_reports(received,version,version_code,device,kind,phase,code,message,detail)"
               " VALUES (?,?,?,?,?,?,?,?,?)",
               (iso_now(), version, version_code, device, kind, phase, code, message, detail_text))
    return {"accepted": True}


def errors_page(db, kind=""):
    kind = kind if re.fullmatch(r"[0-9A-Za-z_\-]{1,24}", kind or "") else ""
    total = db.execute("SELECT COUNT(*) FROM error_reports" + (" WHERE kind=?" if kind else ""),
                       (kind,) if kind else ()).fetchone()[0]
    rows = db.execute("SELECT received,version,version_code,kind,phase,code,message,detail FROM error_reports"
                      + (" WHERE kind=?" if kind else "") +
                      " ORDER BY received DESC, id DESC LIMIT 300",
                      (kind,) if kind else ()).fetchall()
    kinds = [row[0] for row in db.execute(
        "SELECT kind, COUNT(*) c FROM error_reports GROUP BY kind ORDER BY c DESC LIMIT 12").fetchall()]
    chips = ['<a class="chip" href="?">全部</a>']
    for name in kinds:
        active = " active" if name == kind else ""
        chips.append(f'<a class="chip{active}" href="?kind={escape(name)}">{escape(name)}</a>')
    items = []
    for received, version, version_code, name, phase, code, message, detail in rows:
        items.append(
            f'<li class="feedback-entry"><time>{escape(str(received)[:19].replace("T", " "))}</time>'
            f'<span class="feedback-kind">{escape(str(name))} · {escape(str(phase))} · {escape(str(code))}</span>'
            f'<p class="feedback-message">{escape(str(message))}\n'
            f'<small>{escape(str(version))} ({version_code}) · {escape(str(detail)[:280])}</small></p></li>')
    body = (f'<section class="card wide suggestions"><div class="chips">{"".join(chips)}</div>'
            f'<p class="sub">共 {total} 条 · 最多显示最近 300 条 · 北京时间</p>'
            f'<ul class="feedback-list">{"".join(items) or "<li class=\"feedback-entry\">暂无记录</li>"}</ul></section>')
    return admin_document("错误报告", "用户同意后上报的同步失败信息", body, back=True)


def feedback_page(db, category=""):
    category = category if category in SUGGESTION_TYPES else ""
    if category:
        total = db.execute("SELECT COUNT(*) FROM suggestions WHERE status!='cancelled' AND category=?", (category,)).fetchone()[0]
        rows = db.execute("SELECT received,category,message,image FROM suggestions WHERE status!='cancelled' AND category=? "
                          "ORDER BY received DESC, rowid DESC LIMIT 500", (category,)).fetchall()
    else:
        total = db.execute("SELECT COUNT(*) FROM suggestions WHERE status!='cancelled'").fetchone()[0]
        rows = db.execute("SELECT received,category,message,image FROM suggestions WHERE status!='cancelled' "
                          "ORDER BY received DESC, rowid DESC LIMIT 500").fetchall()
    rows = ((received[:19].replace("T", " "), SUGGESTION_TYPES[kind], message, image)
            for received, kind, message, image in rows)
    chips = ['<a class="chip" href="?">全部</a>']
    for key, label in SUGGESTION_TYPES.items():
        active = " active" if key == category else ""
        chips.append(f'<a class="chip{active}" href="?category={key}">{escape(label)}</a>')
    body = (f'<section class="card wide suggestions"><div class="chips">{"".join(chips)}</div>'
            f'<p class="sub">共 {total} 条 · 最多显示最近 500 条 · 北京时间</p>'
            f'{feedback_list(rows)}</section>')
    return admin_document("进度反馈", "按分类查看用户提交的功能建议和问题", body, back=True)


def courses_page(db):
    pending = db.execute("SELECT id,term,course,method,name FROM feedback ORDER BY id DESC LIMIT 500").fetchall()
    rules = db.execute("SELECT term,course,method,name FROM rules ORDER BY term DESC,course LIMIT 500").fetchall()
    body = (f'<section class="card wide"><p class="sub">待审核 {len(pending)} 条 · 已通过 {len(rules)} 条 · '
            f'合并为单列，按待审核优先显示</p>{course_list(pending, rules)}</section>')
    return admin_document("课程反馈与规则", "审核待处理反馈，并查看已通过的课程考核方式", body, back=True)


DEVICE_ACTIONS = (("admin", "设为管理员"), ("user", "设为普通用户"),
                  ("ban", "封禁设备"), ("unban", "解封设备"))
DEVICE_ROLES = {"admin": "管理员", "reviewer": "审核员", "user": "普通用户"}


def normalize_device_search(query):
    # Device codes are public identifiers within this authenticated UI, not login names.
    if not query or not query.strip():
        return ""
    value = query.strip().replace("-", "").replace(" ", "")
    return value.upper() if re.fullmatch(r"[A-Za-z0-9]{1,6}", value) else None


def device_search_form(query=""):
    return f"""<form class="device-search" method="get" action="devices" role="search" aria-label="搜索设备">
<label>搜索设备码<input type="search" name="q" value="{escape(query)}" placeholder="例如 ABC-234 或 ABC"
maxlength="24" autocomplete="off" spellcheck="false"></label>
<button type="submit">搜索</button><a class="button" href="devices">清除</a></form>"""


def devices_list(rows, query=""):
    options = "".join(f'<option value="{value}">{label}</option>' for value, label in DEVICE_ACTIONS)
    cards = []
    for code, role, status, first_seen, last_seen, client_package, client_channel in rows:
        role_label = DEVICE_ROLES.get(role, role)
        status_label = "正常" if status == "active" else "已封禁" if status == "blocked" else status
        client_label = " · ".join(x for x in (client_package, client_channel) if x) or "未上报（旧客户端）"
        cards.append(f"""<li class="device-row">
<div class="device-ident"><strong class="device-code">{escape(code)}</strong>
<p class="device-meta">{escape(role_label)} · {escape(status_label)}</p></div>
<p class="device-meta"><strong>客户端</strong> {escape(client_label)}</p>
<p class="device-meta"><strong>首次出现</strong> <time>{escape((first_seen or "—")[:16].replace("T", " "))}</time></p>
<p class="device-meta"><strong>最近出现</strong> <time>{escape((last_seen or "—")[:16].replace("T", " "))}</time></p>
<details class="device-actions"><summary>设备操作</summary>
<form method="post" action="../admin/device"><input type="hidden" name="code" value="{escape(code)}">
<input type="hidden" name="q" value="{escape(query)}">
<label>选择操作<select name="action" required><option value="" selected disabled>请选择</option>{options}</select></label>
<button type="submit">确认执行</button></form></details></li>""")
    return f'<ul class="device-list">{"".join(cards)}</ul>' if cards else '<p class="empty">暂无设备</p>'


def devices_page(db, message="", query=""):
    query = query.strip()[:24]
    token = normalize_device_search(query)
    columns = "SELECT device_code,role,status,first_seen,last_seen,client_package,client_channel FROM devices"
    ordering = " ORDER BY last_seen DESC,device_code LIMIT 500"
    admins = db.execute("SELECT COUNT(*) FROM devices WHERE role='admin' AND status='active'").fetchone()[0]
    if token is None:
        caption = "请输入 1 至 6 位字母或数字，可以带连字符。"
        listing = '<p class="empty">设备码格式不正确</p>'
    elif token:
        where = " WHERE replace(device_code, '-', '') LIKE ?"
        params = (f"%{token}%",)
        total = db.execute("SELECT COUNT(*) FROM devices" + where, params).fetchone()[0]
        rows = db.execute(columns + where + ordering, params).fetchall()
        caption = f"找到 {total:,} 台设备" + (" · 仅显示最近 500 台" if total > 500 else "")
        listing = devices_list(rows, token) if rows else '<p class="empty">没有匹配的设备</p>'
    else:
        rows = db.execute(columns + ordering).fetchall()
        caption = f"显示最近 {len(rows)} 台设备 · 当前启用 {admins} 台管理员设备 · 最多显示 500 台"
        listing = devices_list(rows)
    notice = f'<p class="sub">{escape(message)}</p>' if message else ""
    body = f"""<section class="card wide devices-panel">
{device_search_form(query)}<p class="sub">{caption}</p>{notice}{listing}
<p class="sub footnote">请先核对设备码，再选择权限或封禁操作。</p></section>"""
    return admin_document("设备与权限", "查看设备状态及权限。", body, back=True)


def change_device(db, code, action):
    if not isinstance(code, str) or not re.fullmatch(r"[A-Z2-9]{3}-[A-Z2-9]{3}", code):
        raise ValueError("device")
    if action not in ("admin", "reviewer", "user", "ban", "unban"):
        raise ValueError("action")
    row = db.execute("SELECT role,status FROM devices WHERE device_code=?", (code,)).fetchone()
    if not row:
        raise ValueError("device")
    role, status = row
    active_admins = db.execute("SELECT COUNT(*) FROM devices WHERE role='admin' AND status='active'").fetchone()[0]
    if action == "admin":
        db.execute("UPDATE devices SET role='admin',status='active' WHERE device_code=?", (code,))
    elif action == "reviewer":
        db.execute("UPDATE devices SET role='reviewer',status='active' WHERE device_code=?", (code,))
    elif action == "user":
        if role == "admin" and active_admins <= 1:
            raise ValueError("last admin")
        db.execute("UPDATE devices SET role='user',status='active' WHERE device_code=?", (code,))
    elif action == "ban":
        if role == "admin" and active_admins <= 1:
            raise ValueError("last admin")
        db.execute("UPDATE devices SET status='blocked' WHERE device_code=?", (code,))
    else:
        db.execute("UPDATE devices SET status='active' WHERE device_code=?", (code,))
    return True


def pending_filter(pending_only, pending_label):
    current = ' class="chip active" aria-current="true"'
    normal = ' class="chip"'
    return (f'<nav class="chips" aria-label="按处理状态筛选">'
            f'<a{normal if pending_only else current} href="?">全部</a>'
            f'<a{current if pending_only else normal} href="?status=pending">{escape(pending_label)}</a></nav>')


def reviews_page(db, pending_only=False):
    where = " WHERE t.status='pending'" if pending_only else ""
    rows = db.execute(
        "SELECT t.task_id,t.target_type,t.target_id,t.claimed_cat_id,t.status,"
        "t.votes_for,t.votes_against,t.votes_skip,t.quorum,t.created_at,t.decided_at,"
        "COALESCE(c.name,'') FROM review_tasks t LEFT JOIN cats c ON c.cat_id=t.claimed_cat_id "
        f"{where} ORDER BY t.created_at DESC LIMIT 300").fetchall()
    names = {"photo": "照片归属", "note": "介绍修改", "appeal": "信息纠错"}
    states = {"pending": "待审", "approved": "通过", "rejected": "拒绝"}
    items = []
    for task_id, target_type, target_id, cat_id, state, yes, no, skip, quorum, created, decided, cat_name in rows:
        decided_text = (decided or "")[:19].replace("T", " ")
        items.append(f"""<tr><td><strong>{escape(names.get(target_type, target_type))}</strong><br>
<small>{escape(cat_name or cat_id)}</small></td>
<td><code>{escape(target_id[:10])}…</code></td><td>{escape(states.get(state, state))}</td>
<td>{yes} / {no} / {skip}</td><td>{quorum}</td><td>{escape(decided_text or "—")}</td>
<td>{escape((created or "")[:19].replace("T", " "))}</td></tr>""")
    body = f"""<section class="card wide">{pending_filter(pending_only, "仅待公审")}<p class="sub">最多 300 条公审任务 · 票数顺序为 确认 / 否定 / 不确定 · 最多 5 票</p>
    <div class="table-scroll history-table" tabindex="0" role="region" aria-label="记录明细，可横向查看"><table><thead><tr><th>类型 / 猫</th><th>对象</th><th>结果</th><th>票数</th><th>门槛</th><th>决定时间</th><th>创建时间</th></tr></thead>
    <tbody>{''.join(items) or '<tr><td colspan="7">暂无公审记录</td></tr>'}</tbody></table></div></section>"""
    return admin_document("公审历史", "查看照片归属、介绍修改和信息纠错的投票结果。", body, back=True)


def appeals_page(db, pending_only=False):
    where = " WHERE a.status='pending'" if pending_only else ""
    rows = db.execute(
        "SELECT a.appeal_id,a.target_type,a.target_id,a.reason_type,a.detail,"
        "a.suggest_name,a.suggest_status,a.status,a.created_at,a.resolved_at,"
        "COALESCE((SELECT c.name FROM cats c JOIN cat_photos p ON p.cat_id=c.cat_id "
        "          WHERE p.photo_id=a.target_id),(SELECT c.name FROM cats c JOIN cat_note_revisions r "
        "          ON r.cat_id=c.cat_id WHERE r.revision_id=a.target_id),"
        "         (SELECT c.name FROM cats c WHERE c.cat_id=a.target_id),a.target_id) "
        f"FROM appeals a{where} ORDER BY a.created_at DESC LIMIT 500").fetchall()
    reasons = {"name": "名字有误", "photo": "照片不是这只猫", "status": "状态有误",
               "duplicate": "重复档案", "copyright": "侵权或不想展示", "other": "其他"}
    states = {"pending": "待公审", "approved": "已通过", "rejected": "未通过", "cancelled": "已撤销"}
    body = f"""<section class="card wide">
    {pending_filter(pending_only, "仅待公审")}<p class="sub">最多 500 条纠错 · 待公审的记录可以由管理员撤销 · 撤销后保留历史</p>
    <p class="actions"><a class="button" href="changes">查看变更记录</a></p>
    <div class="table-scroll history-table" tabindex="0" role="region" aria-label="记录明细，可横向查看"><table><thead><tr><th>猫</th><th>问题</th><th>说明 / 建议</th><th>状态</th><th>提交时间</th><th>处理时间</th><th>操作</th></tr></thead>
    <tbody>{''.join(
        f"<tr><td><strong>{escape(name)}</strong><br><small>{escape(appeal_id)}</small></td>"
        f"<td>{escape(reasons.get(reason, reason))}</td>"
        f"<td>{escape(detail or '—')}"
        + (f"<br><small>名字 → {escape(suggest_name)}</small>" if suggest_name else "")
        + (f"<br><small>状态 → {escape(suggest_status)}</small>" if suggest_status else "")
        + f"</td><td>{escape(states.get(state, state))}</td>"
        f"<td>{escape((created or '')[:19].replace('T', ' '))}</td>"
        f"<td>{escape((resolved or '—')[:19].replace('T', ' '))}</td>"
        f"<td>{'<form method=\\"post\\" action=\\"appeals/cancel\\"><input type=\\"hidden\\" name=\\"id\\" value=\\"' + escape(appeal_id) + '\\"><button name=\\"decision\\" value=\\"cancel\\">撤销纠错</button></form>' if state == 'pending' else '—'}</td></tr>"
        for appeal_id, target_type, target_id, reason, detail, suggest_name, suggest_status,
        state, created, resolved, name in rows
    ) or '<tr><td colspan="7">暂无纠错记录</td></tr>'}</tbody></table></div>
    </section>"""
    return admin_document("纠错记录", "查看纠错公审状态和自动修改建议；待公审的纠错可在这里撤销。",
                          body, back=True)


def admin_cancel_appeal(db, appeal_id):
    row = db.execute("SELECT status FROM appeals WHERE appeal_id=?", (appeal_id,)).fetchone()
    if not row:
        raise ValueError("not found")
    if row[0] != "pending":
        raise ValueError("processed")
    db.execute("DELETE FROM review_votes WHERE task_id IN "
               "(SELECT task_id FROM review_tasks WHERE target_type='appeal' AND target_id=?)", (appeal_id,))
    db.execute("DELETE FROM review_tasks WHERE target_type='appeal' AND target_id=?", (appeal_id,))
    db.execute("UPDATE appeals SET status='cancelled',resolved_at=? WHERE appeal_id=? AND status='pending'",
               (iso_now(), appeal_id))
    return {"accepted": True}


def changes_page(db):
    rows = db.execute(
        "SELECT l.id,COALESCE(c.name,l.cat_id),l.field,l.old_value,l.new_value,l.source,l.actor,l.created_at "
        "FROM cat_change_log l LEFT JOIN cats c ON c.cat_id=l.cat_id "
        "ORDER BY l.id DESC LIMIT 500").fetchall()
    labels = {"name": "猫名", "status": "状态", "photo_removed": "移除照片", "cover": "封面", "note": "介绍"}
    actors = {"admin": "管理员", "public-review": "公审"}
    body = f"""<section class="card wide">
    <p class="sub">纠错公审和管理员修改记录 · 最近 500 条</p>
    <div class="table-scroll history-table" tabindex="0" role="region" aria-label="记录明细，可横向查看"><table><thead><tr><th>猫</th><th>变更</th><th>原值</th><th>新值</th><th>来源</th><th>操作者</th><th>时间</th></tr></thead>
    <tbody>{''.join(
        f"<tr><td><strong>{escape(name)}</strong></td><td>{escape(labels.get(field, field))}</td>"
        f"<td><code>{escape((old_value or '—')[:80])}</code></td>"
        f"<td><code>{escape((new_value or '—')[:80])}</code></td>"
        f"<td>{escape(source or '—')}</td><td>{escape(actors.get(actor, actor) or '—')}</td>"
        f"<td>{escape((created or '')[:19].replace('T', ' '))}</td></tr>"
        for _id, name, field, old_value, new_value, source, actor, created in rows
    ) or '<tr><td colspan="7">暂无变更记录</td></tr>'}</tbody></table></div>
    </section>"""
    return admin_document("变更记录", "查看纠错公审和管理员修改留下的改名、改状态、改介绍、移除照片和换封面记录。",
                          body, back=True)


def dashboard_queue(db):
    items = (
        ("课程反馈", "courses", db.execute("SELECT COUNT(*) FROM feedback").fetchone()[0]),
        ("待公审", "reviews?status=pending", db.execute("SELECT COUNT(*) FROM review_tasks WHERE status='pending'").fetchone()[0]),
        ("待处理纠错", "appeals?status=pending", db.execute("SELECT COUNT(*) FROM appeals WHERE status='pending'").fetchone()[0]),
    )
    return "".join(
        f'<a class="queue-link" href="admin/{route}">{name} <b class="{"has-work" if count else ""}">{count:,}</b></a>'
        for name, route, count in items
    )


def dashboard_trend(trend, start, end):
    if not trend:
        return '<p class="empty">所选日期内暂无使用记录</p>'
    values = {day: active for day, active, _ in trend}
    graph_start = max(start, end - timedelta(days=59))
    days = [str(graph_start + timedelta(days=n)) for n in range((end - graph_start).days + 1)]
    peak = max((values.get(day, 0) for day in days), default=0) or 1
    bars = "".join(
        f'<div class="chart-bar" style="--bar:{values.get(day, 0) * 100 / peak:.2f}%" '
        f'title="{day} · {values.get(day, 0):,} 台"></div>'
        for day in days
    )
    detail = table(("北京时间", "活跃安装", "启动次数"), trend, label="每日使用明细")
    return (f'<div class="chart-scroll" tabindex="0" role="region" aria-label="每日活跃安装趋势，可横向查看">'
            f'<div class="chart-grid" aria-hidden="true">{bars}</div></div>'
            f'<div class="chart-axis"><span>{graph_start}</span><span>{end}</span></div>'
            f'<details><summary>查看所选日期的每日活跃和启动次数</summary>{detail}</details>')


def module_tree(counts):
    shown = set()

    def item(node):
        key, children = node
        shown.add(key)
        name = escape(MODULE_LABELS.get(key, key))
        label = (f'<span class="module-node"><span>{name}</span>'
                 f'<strong>{counts.get(key, 0):,}</strong></span>')
        if children:
            subtree = "".join(item(child) for child in children)
            return f'<li><details><summary>{label}</summary><ul class="module-children">{subtree}</ul></details></li>'
        return f'<li>{label}</li>'

    rows = "".join(item(node) for node in MODULE_TREE)
    rows += "".join(item((key, ())) for key in sorted(counts.keys() - shown))
    return f'<ul class="module-tree" aria-label="模块层级与打开次数">{rows}</ul>'


def login_sync_list(rates):
    def count_pair(label, ok, failed):
        if not ok and not failed:
            return f'<p>{label}：无记录</p>'
        return f'<p>{label}：{ok:,} 成功 / {failed:,} 失败</p>'
    rows = []
    for name, login_ok, login_fail, sync_ok, sync_fail, rate in rates:
        ok = count_pair("登录", login_ok, login_fail)
        sync = count_pair("同步", sync_ok, sync_fail)
        badge = f"同步成功率 {rate}" if rate != "—" else "同步成功率 —"
        rows.append(f'<li class="rate-row"><strong>{escape(name)}</strong>{ok}{sync}'
                    f'<span class="rate-percent">{escape(badge)}</span></li>')
    return f'<ul class="rate-list" aria-label="各接口登录和同步统计">{"".join(rows)}</ul>'


def usage_totals(db, start, end):
    return db.execute(
        """SELECT COUNT(DISTINCT install), COALESCE(SUM(CASE WHEN event='open' THEN n ELSE 0 END), 0)
           FROM activity WHERE day BETWEEN ? AND ?""", (str(start), str(end))
    ).fetchone()


def usage_delta(current, previous):
    if previous == 0:
        return ("up", "新增记录") if current else ("flat", "两段均无记录")
    if current == previous:
        return "flat", "持平 0%"
    delta = current - previous
    return ("up" if delta > 0 else "down",
            f'{"↑" if delta > 0 else "↓"} {abs(delta) / previous:.1%}')


def usage_comparison(db, start, end, *, day=None):
    day = day if day is not None else today()
    complete_end = min(end, day - timedelta(days=1))
    title = '<section class="compare-panel" aria-label="用量增减"><h3>对比上一段等长日期</h3>'
    if complete_end < start:
        return title + '<p class="empty">今天尚未结束，暂不比较增减。</p></section>'
    length = (complete_end - start).days + 1
    if start.toordinal() <= length:
        return title + '<p class="empty">没有可比较的上一段日期。</p></section>'
    previous_start = start - timedelta(days=length)
    previous_end = start - timedelta(days=1)
    current = usage_totals(db, start, complete_end)
    previous = usage_totals(db, previous_start, previous_end)
    cards = []
    for label, now, old in zip(("活跃安装（去重）", "启动次数"), current, previous):
        tone, description = usage_delta(now, old)
        cards.append(f'<div class="compare-card"><dt>{label}</dt><dd><strong class="compare-number">{now:,}</strong>'
                     f'<span class="compare-tag compare-{tone}">{description}</span><br>'
                     f'<span class="compare-old">上段 {old:,}</span></dd></div>')
    partial = "；今天未结束，不计入对比" if complete_end < end else ""
    return (f'{title}<p class="compare-period">{start:%m-%d}～{complete_end:%m-%d} 对比 '
            f'{previous_start:%m-%d}～{previous_end:%m-%d} · 各 {length} 天{partial}</p>'
            f'<dl class="compare-grid">{"".join(cards)}</dl></section>')


def dashboard(db, start, end):
    count, (daily, weekly, monthly), trend, counts, versions, rates = report(db, start, end)
    suggestions = db.execute(
        "SELECT received,category,message,image FROM suggestions WHERE status!='cancelled' ORDER BY received DESC, rowid DESC LIMIT 6"
    ).fetchall()
    suggestion_total = db.execute("SELECT COUNT(*) FROM suggestions WHERE status!='cancelled'").fetchone()[0]
    suggestion_rows = ((received[:19].replace("T", " "), SUGGESTION_TYPES[category], message, image)
                       for received, category, message, image in suggestions)
    pending = db.execute("SELECT id,term,course,method,name FROM feedback ORDER BY id DESC LIMIT 500").fetchall()
    rules = db.execute("SELECT term,course,method,name FROM rules ORDER BY term DESC,course LIMIT 500").fetchall()
    metrics = "".join(f'<div class="metric"><dt>{name}</dt><dd>{value:,}</dd></div>'
                      for name, value in (("累计参与安装", count), ("日活安装", daily),
                                          ("周活安装", weekly), ("月活安装", monthly)))
    module_counts = {target: n for kind, target, n in counts if kind == "module" and target != "sportsGrades"}
    localized_rates = ((ENDPOINT_LABELS.get(key, key), *row) for key, *row in rates)
    body = f"""
<section class="card queue" aria-labelledby="queue-title">
<h2 id="queue-title">待处理事项</h2>
<p class="sub">不受统计日期影响；纠错任务可能同时计入待公审。</p>
<div class="queue-grid">{dashboard_queue(db)}</div></section>
<div class="stats-head"><h2>使用统计</h2></div>
<form method="get" class="filters card" aria-label="筛选统计日期">
<label>开始日期<input name="from" type="date" value="{escape(str(start))}" required></label>
<label>结束日期<input name="to" type="date" value="{escape(str(end))}" required></label>
<button type="submit">应用筛选</button></form>
<dl class="metrics">{metrics}</dl>
<p class="sub footnote">北京时间 · 日、周、月活跃以所选结束日为准</p>
<div class="panels">
<section class="card wide"><h2>每日活跃安装</h2><p class="sub">柱高表示当天的活跃安装量，图表最多显示所选范围内最近 60 天。</p>
{usage_comparison(db, start, end)}
{dashboard_trend(trend, start, end)}</section>
<section class="card wide suggestions">
{section_head("进度反馈", f"共 {suggestion_total} 条 · 最近 6 条预览", "admin/feedback", "查看全部")}
{feedback_list(suggestion_rows, preview=True)}</section>
<section class="card module-panel"><h2>模块打开次数</h2><p class="sub">按主入口分组，可展开子模块。各项只显示自身上报次数，父级不累加子级。</p>{module_tree(module_counts)}</section>
<section class="card"><h2>版本分布</h2>{table(("版本", "客户端", "参与安装"), [(version, "Kotlin" if family == "kotlin" else "Java", n) for version, family, n in versions], label="版本分布")}</section>
<section class="card wide rate-panel"><h2>登录与同步</h2>{login_sync_list(localized_rates)}</section>
<section class="card wide">
{section_head("课程反馈与规则", "各显示最近 3 条待审核和已通过记录", "admin/courses", "查看全部")}
{course_list(pending[:3], rules[:3])}
</section>
</div>"""
    return admin_document("使用概览", "统计仅覆盖开启上报的安装，不等于学生人数。", body)


def iso_now(timespec="seconds"):
    return datetime.now(BEIJING).isoformat(timespec=timespec)


def new_device_code():
    alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    return "".join(secrets.choice(alphabet) for _ in range(3)) + "-" + "".join(
        secrets.choice(alphabet) for _ in range(3))


def device_hash(token):
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def register_device(db, token, requested_code="", legacy_token="", client_package="", client_channel=""):
    if not isinstance(token, str) or not re.fullmatch(r"[A-Za-z0-9_-]{16,128}", token):
        raise ValueError("device")
    if not isinstance(client_package, str) or not CLIENT_PACKAGE.fullmatch(client_package):
        client_package = ""
    if not isinstance(client_channel, str) or not CLIENT_CHANNEL.fullmatch(client_channel):
        client_channel = ""
    digest = device_hash(token)
    def lookup():
        return db.execute("SELECT device_code,role,status,last_seen_epoch FROM devices WHERE device_hash=?",
                          (digest,)).fetchone()

    now = int(time.time())
    row = lookup()
    if row and (row[2] != "active" or now - (row[3] or 0) < 600):
        if identity.is_retired(db, digest):
            return digest, "", "user", "blocked"
        return digest, *row[:3]
    db.execute("BEGIN IMMEDIATE")
    # A retired credential cannot be issued a second device or used for a downgrade.
    if identity.is_retired(db, digest):
        db.commit()
        return digest, "", "user", "blocked"
    row = lookup()
    if row:
        if row[2] == "active" and now - (row[3] or 0) >= 600:
            db.execute("UPDATE devices SET last_seen=?,last_seen_epoch=?,"
                       "client_package=CASE WHEN ?<>'' THEN ? ELSE client_package END,"
                       "client_channel=CASE WHEN ?<>'' THEN ? ELSE client_channel END WHERE device_hash=?",
                       (iso_now(), now, client_package, client_package, client_channel, client_channel, digest))
        db.commit()
        return digest, *row[:3]
    # Keep the original v1 path for untouched identities only.
    if isinstance(legacy_token, str) and legacy_token != token:
        old_digest = device_hash(legacy_token)
        if identity.is_protected(db, old_digest):
            db.commit()
            return digest, "", "user", "blocked"
        old = db.execute("SELECT device_code, role, status FROM devices WHERE device_hash=?",
                         (old_digest,)).fetchone()
        if old:
            try:
                db.execute("UPDATE devices SET device_hash=?,last_seen=?,last_seen_epoch=?,"
                           "client_package=CASE WHEN ?<>'' THEN ? ELSE client_package END,"
                           "client_channel=CASE WHEN ?<>'' THEN ? ELSE client_channel END WHERE device_hash=?",
                           (digest, iso_now(), now, client_package, client_package,
                            client_channel, client_channel, old_digest))
                db.commit()
                return digest, old[0], old[1], old[2]
            except sqlite3.IntegrityError:
                pass
    code = requested_code if isinstance(requested_code, str) and re.fullmatch(
        r"[A-Z2-9]{3}-[A-Z2-9]{3}", requested_code) else new_device_code()
    for _ in range(8):
        if not db.execute("SELECT 1 FROM devices WHERE device_code=?", (code,)).fetchone():
            break
        code = new_device_code()
    else:
        raise ValueError("device code")
    stamp = iso_now()
    db.execute("INSERT INTO devices(device_hash, device_code, role, status, first_seen, last_seen, last_seen_epoch, "
               "client_package, client_channel) VALUES (?,?,?,?,?,?,?,?,?)",
               (digest, code, "user", "active", stamp, stamp, now, client_package, client_channel))
    db.commit()
    return digest, code, "user", "active"


def thumb_data(path):
    try:
        return "data:image/jpeg;base64," + base64.b64encode(Path(path).read_bytes()).decode()
    except OSError:
        return ""


def webp_data(path):
    try:
        return "data:image/webp;base64," + base64.b64encode(Path(path).read_bytes()).decode()
    except OSError:
        return ""


def invalidate_cover(cat_id):
    try:
        (CAT_DIR / "covers" / (cat_id + ".webp")).unlink()
    except OSError:
        pass


def photo_mark(mark):
    if not isinstance(mark, dict):
        raise ValueError("mark")
    x, y = mark.get("x"), mark.get("y")
    if x is None and y is None:
        return None, None
    if any(type(value) not in (float, int) or not 0 <= value <= 1 for value in (x, y)):
        raise ValueError("mark position")
    return x, y


def add_photo_tag(db, photo_id, cat_id, digest, mark, approved=False):
    x, y = photo_mark(mark)
    tag_id = secrets.token_hex(16)
    db.execute("INSERT INTO cat_photo_tags(tag_id,photo_id,cat_id,device_hash,status,x,y) VALUES(?,?,?,?,?,?,?)",
               (tag_id, photo_id, cat_id, digest, "approved" if approved else "pending", x, y))
    if not approved:
        db.execute("INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) "
                   "VALUES(?,?,?,?,?,?,?)", (tag_id, "tag", tag_id, cat_id, "pending", 5, iso_now()))
    return tag_id


class StrictDirectForbidden(ValueError):
    """Strict v2 direct uploads cannot silently become public-review submissions."""


def save_cat_photo(db, token, cat_id, cat_name, image_value, caption="", raw=False, direct=False,
                   marks=None, unknown_cats=False, *, strict_direct=False):
    digest, code, role, status = register_device(db, token)
    if direct and strict_direct and (status != "active" or role != "admin"):
        raise StrictDirectForbidden("direct forbidden")
    if status != "active":
        raise ValueError("device blocked")
    direct = bool(direct and role == "admin")
    if not isinstance(cat_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id):
        cat_id = ""
    if not isinstance(cat_name, str):
        cat_name = ""
    cat_name = cat_name.strip()[:60]
    if not cat_id and not cat_name:
        raise ValueError("cat")
    if not isinstance(image_value, str) or not image_value.startswith("data:image/"):
        raise ValueError("image")
    try:
        raw = base64.b64decode(image_value.split(",", 1)[1], validate=True)
    except Exception:
        raise ValueError("image")
    if not (200 <= len(raw) <= 6 * 1024 * 1024):
        raise ValueError("size")
    try:
        from PIL import Image, ImageOps
        image = Image.open(io.BytesIO(raw))
        image.verify()
        image = Image.open(io.BytesIO(raw)).convert("RGB")
        if image.width < 120 or image.height < 120 or image.width > 6000 or image.height > 6000:
            raise ValueError("dimensions")
        image = ImageOps.exif_transpose(image)
        image.thumbnail((2000, 2000))
        resample = getattr(Image, "Resampling", Image).LANCZOS
        thumb = ImageOps.fit(image, (300, 300), method=resample)
    except Exception:
        raise ValueError("image")
    if marks is not None and (not isinstance(marks, list) or len(marks) > 8):
        raise ValueError("photo marks")
    selected = {}
    for mark in marks or []:
        photo_mark(mark)
        key = mark.get("cat_id")
        if (not isinstance(key, str) or key in selected or
                (key != cat_id and not db.execute("SELECT 1 FROM cats WHERE cat_id=?", (key,)).fetchone())):
            raise ValueError("marked cat")
        selected[key] = mark
    if len(selected) + (cat_id not in selected) > 8:
        raise ValueError("photo marks")
    group = bool(selected or unknown_cats)
    photo_id = secrets.token_hex(16)
    (CAT_DIR / "original").mkdir(parents=True, exist_ok=True)
    (CAT_DIR / "thumb").mkdir(parents=True, exist_ok=True)
    original_path = CAT_DIR / "original" / (photo_id + ".jpg")
    thumb_path = CAT_DIR / "thumb" / (photo_id + ".jpg")
    try:
        if raw and image_value.startswith("data:image/jpeg"):
            original_path.write_bytes(raw)
        else:
            image.save(original_path, "JPEG", quality=90, optimize=True)
        thumb.save(thumb_path, "JPEG", quality=82, optimize=True)
        assets = photo_assets(original_path, photo_id, private=not direct)
        identity.lock_write(db, digest)
        # Authorization at admission does not survive expensive image processing by itself.
        account = db.execute("SELECT role,status FROM devices WHERE device_hash=?", (digest,)).fetchone()
        if not account or account[1] != "active" or (direct and account[0] != "admin"):
            if direct and strict_direct:
                raise StrictDirectForbidden("direct forbidden")
            raise ValueError("device blocked")
        if cat_id:
            if not db.execute("SELECT 1 FROM cats WHERE cat_id=?", (cat_id,)).fetchone():
                db.execute("INSERT INTO cats(cat_id,name,status,created_at) VALUES(?,?,?,?)",
                           (cat_id, cat_name or cat_id, "pending", iso_now()))
        else:
            cat_id = "new-" + secrets.token_hex(8)
            db.execute("INSERT INTO cats(cat_id,name,status,created_at) VALUES(?,?,?,?)",
                       (cat_id, cat_name, "pending", iso_now()))
        stamp = iso_now()
        status = "approved" if direct else "pending"
        db.execute("INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,"
                   "caption,status,created_at,reviewed_at,thumb_revision,browse_revision,group_photo,unknown_cats) "
                   "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                   (photo_id, cat_id, digest, str(original_path), str(thumb_path),
                    str(caption or "")[:120], status, stamp, stamp if direct else None, *assets, group, unknown_cats))
        result = {"photo_id": photo_id, "status": status, "cat_id": cat_id, "thumb": thumb_data(thumb_path)}
        if group:
            primary = add_photo_tag(db, photo_id, cat_id, digest, selected.pop(cat_id, {}), direct)
            for key, mark in selected.items():
                add_photo_tag(db, photo_id, key, digest, mark, direct)
            if not direct:
                result["task_id"] = primary
        if direct:
            result["direct"] = True
        elif not group:
            task_id = secrets.token_hex(16)
            db.execute("INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,"
                       "quorum,created_at) VALUES(?,?,?,?,?,?,?)",
                       (task_id, "photo", photo_id, cat_id, "pending", 5, stamp))
            result["task_id"] = task_id
        invalidate_cover(cat_id)
        return result
    except Exception:
        remove_photo_files(photo_id)
        raise


def save_import_photo(db, data):
    if not isinstance(data, dict):
        raise ValueError("data")
    cat_id = data.get("cat_id")
    cat_name = data.get("cat_name")
    if not isinstance(cat_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id):
        raise ValueError("cat")
    if not isinstance(cat_name, str) or not cat_name.strip():
        raise ValueError("cat")
    cat_name = cat_name.strip()[:60]
    status = data.get("status") if data.get("status") in ("campus", "adopted", "missing", "pending", "deceased") else "campus"
    image_value = data.get("image")
    if not isinstance(image_value, str) or not image_value.startswith("data:image/"):
        raise ValueError("image")
    try:
        raw = base64.b64decode(image_value.split(",", 1)[1], validate=True)
    except Exception:
        raise ValueError("image")
    if not (200 <= len(raw) <= 6 * 1024 * 1024):
        raise ValueError("size")
    try:
        from PIL import Image, ImageOps
        image = Image.open(io.BytesIO(raw))
        image.verify()
        image = Image.open(io.BytesIO(raw)).convert("RGB")
        if image.width < 120 or image.height < 120 or image.width > 6000 or image.height > 6000:
            raise ValueError("dimensions")
        image = ImageOps.exif_transpose(image)
        image.thumbnail((2000, 2000))
        resample = getattr(Image, "Resampling", Image).LANCZOS
        thumb = image.copy()
        thumb.thumbnail((300, 300), resample)
    except Exception:
        raise ValueError("image")
    photo_id = data.get("photo_id")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        photo_id = secrets.token_hex(16)
    replace = data.get("replace") is True
    db.execute("BEGIN IMMEDIATE")
    exists = db.execute("SELECT 1 FROM cat_photos WHERE photo_id=?", (photo_id,)).fetchone()
    if exists and not replace:
        return {"photo_id": photo_id, "status": "exists"}
    if exists and db.execute(
            "SELECT 1 FROM cat_photos p WHERE p.photo_id=? AND (p.group_photo OR "
            "EXISTS(SELECT 1 FROM cat_photo_tags t WHERE t.photo_id=p.photo_id))", (photo_id,)).fetchone():
        raise ValueError("photo has identity tags")
    (CAT_DIR / "original").mkdir(parents=True, exist_ok=True)
    (CAT_DIR / "thumb").mkdir(parents=True, exist_ok=True)
    source_id = photo_id + "." + secrets.token_hex(8)
    original_path = CAT_DIR / "original" / (source_id + ".jpg")
    thumb_path = CAT_DIR / "thumb" / (source_id + ".jpg")
    if data.get("raw") is True and image_value.startswith("data:image/jpeg"):
        original_path.write_bytes(raw)
    else:
        image.save(original_path, "JPEG", quality=92, optimize=True)
    thumb_raw = None
    thumb_value = data.get("thumb")
    if isinstance(thumb_value, str) and thumb_value.startswith("data:image/jpeg"):
        try:
            thumb_raw = base64.b64decode(thumb_value.split(",", 1)[1], validate=True)
            if not 200 <= len(thumb_raw) <= 2 * 1024 * 1024:
                thumb_raw = None
            else:
                Image.open(io.BytesIO(thumb_raw)).verify()
        except Exception:
            thumb_raw = None
    if thumb_raw:
        thumb_path.write_bytes(thumb_raw)
    else:
        thumb.save(thumb_path, "JPEG", quality=88, optimize=True)
    thumb_revision, browse_revision = photo_assets(original_path, photo_id)
    stamp = iso_now("microseconds")
    db.execute("INSERT OR IGNORE INTO cats(cat_id,name,status,created_at) VALUES(?,?,?,?)",
               (cat_id, cat_name, status, stamp))
    if exists:
        db.execute("UPDATE cat_photos SET cat_id=?,original_path=?,thumb_path=?,caption=?,"
                   "status='approved',reviewed_at=?,thumb_revision=?,browse_revision=? WHERE photo_id=?",
                   (cat_id, str(original_path), str(thumb_path), "单猫确认压缩导入", stamp,
                    thumb_revision, browse_revision, photo_id))
    else:
        db.execute("INSERT INTO cat_photos(photo_id,cat_id,device_hash,original_path,thumb_path,"
                   "caption,status,created_at,reviewed_at,thumb_revision,browse_revision) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                   (photo_id, cat_id, "bulk-import", str(original_path), str(thumb_path),
                    "单猫确认压缩导入", "approved", stamp, stamp, thumb_revision, browse_revision))
    invalidate_browse(photo_id)
    invalidate_cover(cat_id)
    return {"photo_id": photo_id, "status": "replaced" if exists else "approved"}


def versioned_asset(source, kind, identifier, private=False):
    from PIL import Image, ImageOps
    from tempfile import NamedTemporaryFile

    size, quality = {"view": (360, 78), "browse": (1080, 80), "covers": (160, 80)}[kind]
    folder = CAT_DIR / "pending" / kind if private else CAT_DIR / kind
    folder.mkdir(parents=True, exist_ok=True)
    with Image.open(source) as original:
        image = ImageOps.exif_transpose(original).convert("RGB")
    image.thumbnail((size, size), Image.Resampling.LANCZOS)
    with NamedTemporaryFile(dir=folder, suffix=".tmp", delete=False) as temporary:
        staged = Path(temporary.name)
    try:
        image.save(staged, "WEBP", quality=quality, method=6)
        content = staged.read_bytes()
        with Image.open(io.BytesIO(content)) as check:
            if check.format != "WEBP" or max(check.size) > size:
                raise ValueError("derived image")
            check.load()
        revision = hashlib.sha256(content).hexdigest()
        target = folder / f"{identifier}.{revision}.webp"
        # Nginx workers may run as a different user from the service.
        staged.chmod(0o644)
        os.replace(staged, target)
        return revision
    finally:
        staged.unlink(missing_ok=True)


def photo_assets(source, photo_id, private=False):
    return tuple(versioned_asset(source, kind, photo_id, private) for kind in ("view", "browse"))


def publish_review_assets(photo_id, assets):
    for kind, revision in zip(("view", "browse"), assets):
        name = f"{photo_id}.{revision}.webp"
        target = CAT_DIR / kind / name
        target.parent.mkdir(parents=True, exist_ok=True)
        if not target.is_file():
            try:
                os.link(CAT_DIR / "pending" / kind / name, target)
            except FileExistsError:
                pass


def asset_url(kind, identifier, revision):
    filename = f"{identifier}.{revision}.webp"
    if revision and (CAT_DIR / kind / filename).is_file():
        return f"{MEDIA_BASE}/{kind}/{filename}"
    return ""


# Version keys are read in the same SQLite snapshot as their contents.
# Caches are process-local, with one builder at a time for concurrent misses.
_catalog_cache_lock = threading.Lock()
_catalog_cache = (None, (), frozenset())
_gallery_cache_lock = threading.Lock()
_gallery_cache = OrderedDict()
_GALLERY_CACHE_LIMIT = 128


def _catalog_snapshot(db, version):
    global _catalog_cache
    with _catalog_cache_lock:
        if _catalog_cache[0] == version:
            return _catalog_cache[1:]
        rows = db.execute(
            "SELECT c.cat_id,c.name,c.status,COUNT(p.photo_id),MAX(p.reviewed_at),"
            "COALESCE((SELECT text FROM cat_notes n WHERE n.cat_id=c.cat_id),''),"
            "c.gallery_revision,c.cover_revision,latest.photo_id,latest.thumb_revision "
            "FROM cats c LEFT JOIN cat_gallery_members m ON m.cat_id=c.cat_id "
            "LEFT JOIN cat_photos p ON p.photo_id=m.photo_id "
            "LEFT JOIN cat_photos latest ON latest.photo_id=("
            "SELECT cover.photo_id FROM cat_gallery_members member JOIN cat_photos cover USING(photo_id) "
            "WHERE member.cat_id=c.cat_id "
            "ORDER BY cover.reviewed_at DESC,cover.photo_id DESC LIMIT 1) "
            "WHERE c.cat_id NOT LIKE 'cat-multi%' GROUP BY c.cat_id ORDER BY c.name").fetchall()
        items = []
        for cat_id, name, status, count, updated_at, description, gallery, cover, photo_id, thumbnail in rows:
            cover_revision = cover or thumbnail or ""
            revision = hashlib.sha256(json.dumps(
                (name, status, description, gallery, cover_revision, photo_id), separators=(",", ":")
            ).encode("utf-8")).hexdigest()[:24]
            item = {"cat_id": cat_id, "name": name, "status": status, "photo_count": count,
                    "updated_at": updated_at or "", "description": description,
                    "photo_revision": str(gallery), "revision": revision, "cover_revision": cover_revision}
            media = ("covers", cat_id, cover) if cover else ("view", photo_id, thumbnail)
            items.append((item, media))
        items = tuple(items)
        ids = frozenset(item["cat_id"] for item, _ in items)
        # An older read snapshot can finish after a newer one. Do not evict the newer data.
        if _catalog_cache[0] is None or int(version) >= int(_catalog_cache[0]):
            _catalog_cache = (version, items, ids)
        return items, ids


def cat_catalog(db, token, known=None, cover_ids=None, known_version=None):
    _digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    db.execute("BEGIN")
    version = str(db.execute("SELECT revision FROM catalog_state WHERE id=1").fetchone()[0])
    if known is not None and version == known_version:
        db.commit()
        return {"version": version, "cats": [], "removed": []}
    items, ids = _catalog_snapshot(db, version)
    db.commit()
    cats = []
    for item, media in items:
        cat_id = item["cat_id"]
        if cover_ids is not None and cat_id not in cover_ids:
            continue
        if known is None:
            cats.append(dict(item, cover=asset_url(*media)))
        else:
            previous, old_count = known.get(cat_id, ("", 0))
            if item["revision"] != previous:
                cats.append(dict(item, cover=asset_url(*media), photo_delta=item["photo_count"] - old_count))
    removed = [] if known is None else sorted(known.keys() - ids)
    return {"version": version, "cats": cats, "removed": removed}


def cat_ranking(db, token):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    day = today().isoformat()
    db.execute("BEGIN")  # remaining, ranked totals and voted IDs share one snapshot.
    used = db.execute("SELECT COALESCE(SUM(votes),0) FROM cat_votes WHERE day=? AND device_hash=?",
                      (day, digest)).fetchone()[0]
    rows = db.execute(
        "SELECT c.cat_id,c.name,COALESCE(SUM(v.votes),0) FROM cats c "
        "LEFT JOIN cat_votes v ON v.cat_id=c.cat_id "
        "WHERE c.cat_id NOT LIKE 'cat-multi%' AND c.status='campus' "
        "GROUP BY c.cat_id,c.name ORDER BY 3 DESC,c.name LIMIT 50").fetchall()
    voted = [row[0] for row in db.execute(
        "SELECT cat_id FROM cat_votes WHERE day=? AND device_hash=? ORDER BY cat_id",
        (day, digest)).fetchall()]
    db.commit()
    return {"day": day, "scope": "all", "remaining": max(0, 5 - int(used)), "voted": voted,
            "cats": [{"id": cat_id, "name": name, "votes": int(votes)}
                     for cat_id, name, votes in rows]}


def cat_vote(db, token, cat_id, cat_name="", votes=1, cancel=False):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(cat_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id):
        raise ValueError("cat")
    if type(votes) is not int or votes != 1:
        raise ValueError("votes")
    if not isinstance(cat_name, str):
        cat_name = ""
    cat_name = cat_name.strip()[:60]
    day = today().isoformat()
    db.commit()
    identity.lock_write(db, digest)
    used = db.execute("SELECT COALESCE(SUM(votes),0) FROM cat_votes WHERE day=? AND device_hash=?",
                      (day, digest)).fetchone()[0]
    voted = db.execute("SELECT 1 FROM cat_votes WHERE day=? AND device_hash=? AND cat_id=?",
                       (day, digest, cat_id)).fetchone()
    if cancel:
        if voted:
            db.execute("DELETE FROM cat_votes WHERE day=? AND device_hash=? AND cat_id=?", (day, digest, cat_id))
        return {"accepted": True, "cancelled": True, "remaining": max(0, 5 - int(used) + bool(voted))}
    if voted:
        return {"accepted": True, "remaining": max(0, 5 - int(used))}
    if int(used) + votes > 5:
        raise ValueError("votes used")
    if not db.execute("SELECT 1 FROM cats WHERE cat_id=? AND status='campus'", (cat_id,)).fetchone():
        raise ValueError("cat")
    db.execute("INSERT INTO cat_votes(day,device_hash,cat_id,votes,updated_at) VALUES(?,?,?,?,?)",
               (day, digest, cat_id, votes, iso_now()))
    return {"accepted": True, "remaining": max(0, 5 - int(used) - votes)}


def cat_updates(db, token, known, version=None):
    if not isinstance(known, dict):
        raise ValueError("catalog")
    for cat_id, entry in known.items():
        if (not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id) or
                not isinstance(entry, list) or len(entry) != 2 or
                not isinstance(entry[0], str) or not re.fullmatch(r"(?:[a-f0-9]{24})?", entry[0]) or
                type(entry[1]) is not int or entry[1] < 0):
            raise ValueError("catalog entry")
    return cat_catalog(db, token, known, known_version=version)


def delete_photo_review_tasks(db, photo_id):
    target = ("(target_type='photo' AND target_id=?) OR "
              "(target_type='tag' AND target_id IN (SELECT tag_id FROM cat_photo_tags WHERE photo_id=?))")
    db.execute("DELETE FROM review_votes WHERE task_id IN (SELECT task_id FROM review_tasks WHERE " + target + ")",
               (photo_id, photo_id))
    db.execute("DELETE FROM review_tasks WHERE " + target, (photo_id, photo_id))


def cancel_submission(db, token, photo_id):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        raise ValueError("photo")
    row = db.execute("SELECT device_hash,status FROM cat_photos WHERE photo_id=?", (photo_id,)).fetchone()
    if not row or row[0] != digest:
        raise ValueError("not owner")
    if row[1] != "pending":
        raise ValueError("not pending")
    db.commit()
    identity.lock_write(db, digest)
    if not db.execute("SELECT 1 FROM cat_photos WHERE photo_id=? AND device_hash=? AND status='pending'",
                      (photo_id, digest)).fetchone():
        raise ValueError("not pending")
    delete_photo_review_tasks(db, photo_id)
    db.execute("DELETE FROM cat_photo_tags WHERE photo_id=?", (photo_id,))
    db.execute("UPDATE cat_photos SET status='cancelled',reviewed_at=? WHERE photo_id=?",
               (iso_now(), photo_id))
    return {"accepted": True, "cancelled": True}


def admin_cat(db, token, action, cat_id="", name="", status="", note=None):
    _digest, _code, role, state = register_device(db, token)
    if state != "active" or role != "admin":
        raise ValueError("admin required")
    if action not in ("create", "update"):
        raise ValueError("action")
    allowed_status = ("campus", "adopted", "missing", "pending", "deceased")
    if status and status not in allowed_status:
        raise ValueError("status")
    identity.lock_write(db, _digest)
    if action == "create":
        name = str(name or "").strip()[:60]
        if not name:
            raise ValueError("name")
        cat_id = "cat-local-" + secrets.token_hex(8)
        stamp = iso_now()
        db.execute("INSERT INTO cats(cat_id,name,status,created_at) VALUES(?,?,?,?)",
                   (cat_id, name, status or "campus", stamp))
        if isinstance(note, str) and note.strip():
            text = note.strip()[:1200]
            db.execute("INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES(?,?,?,?)",
                       (cat_id, text, stamp, _digest))
        return {"cat_id": cat_id, "name": name, "status": status or "campus", "note": note or ""}
    if not isinstance(cat_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id):
        raise ValueError("cat")
    old_cat = db.execute("SELECT name,status FROM cats WHERE cat_id=?", (cat_id,)).fetchone()
    if old_cat is None:
        raise ValueError("cat")
    old_note = db.execute("SELECT text FROM cat_notes WHERE cat_id=?", (cat_id,)).fetchone()
    fields = []
    values = []
    if name:
        name = str(name).strip()[:60]
        if not name:
            raise ValueError("name")
        if name != old_cat[0]:
            fields.append("name=?")
            values.append(name)
    if status and status != old_cat[1]:
        fields.append("status=?")
        values.append(status)
    if fields:
        values.append(cat_id)
        db.execute("UPDATE cats SET " + ",".join(fields) + " WHERE cat_id=?", values)
    if isinstance(note, str) and note.strip()[:1200] != (old_note[0] if old_note else ""):
        text = note.strip()[:1200]
        db.execute("INSERT INTO cat_notes(cat_id,text,updated_at,updated_by) VALUES(?,?,?,?) "
                   "ON CONFLICT(cat_id) DO UPDATE SET text=excluded.text,"
                   "updated_at=excluded.updated_at,updated_by=excluded.updated_by",
                   (cat_id, text, iso_now(), _digest))
    row = db.execute("SELECT name,status FROM cats WHERE cat_id=?", (cat_id,)).fetchone()
    note_row = db.execute("SELECT text FROM cat_notes WHERE cat_id=?", (cat_id,)).fetchone()
    if old_cat:
        if old_cat[0] != row[0]:
            log_cat_change(db, cat_id, "name", old_cat[0], row[0], "admin", _digest)
        if old_cat[1] != row[1]:
            log_cat_change(db, cat_id, "status", old_cat[1], row[1], "admin", _digest)
    if isinstance(note, str):
        log_cat_change(db, cat_id, "note", old_note[0] if old_note else "", note_row[0] if note_row else "",
                       "admin", _digest)
    return {"cat_id": cat_id, "name": row[0], "status": row[1],
            "note": note_row[0] if note_row else ""}


def my_submissions(db, token):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    rows = db.execute(
        "SELECT p.photo_id,p.cat_id,COALESCE(c.name,p.cat_id),p.caption,p.status,"
        "p.created_at,p.reviewed_at,p.thumb_path "
        "FROM cat_photos p LEFT JOIN cats c ON c.cat_id=p.cat_id "
        "WHERE p.device_hash=? AND p.status IN ('pending','approved','rejected','cancelled') "
        "ORDER BY p.created_at DESC,p.photo_id DESC LIMIT 30", (digest,)).fetchall()
    return {"photos": [{"photo_id": photo_id, "cat_id": cat_id, "cat_name": cat_name,
                        "caption": caption or "", "status": state,
                        "created_at": created_at or "", "reviewed_at": reviewed_at or "",
                        "thumb": thumb_data(thumb) if thumb else ""}
                       for photo_id, cat_id, cat_name, caption, state, created_at, reviewed_at, thumb in rows]}


def _cat_original_path(db, token, photo_id):
    _digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        raise ValueError("photo")
    row = db.execute("SELECT original_path FROM cat_photos WHERE photo_id=? AND status='approved'",
                     (photo_id,)).fetchone()
    if not row:
        raise ValueError("photo")
    path = Path(row[0])
    if not path.is_file() or path.stat().st_size > 8 * 1024 * 1024:
        raise ValueError("photo")
    return path


def cat_photo(db, token, photo_id):
    return {"image": thumb_data(_cat_original_path(db, token, photo_id))}


def _cat_preview_path(db, token, photo_id):
    _digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        raise ValueError("photo")
    row = db.execute("SELECT browse_revision FROM cat_photos WHERE photo_id=? AND status='approved'",
                     (photo_id,)).fetchone()
    path = CAT_DIR / "browse" / f"{photo_id}.{row[0]}.webp" if row and row[0] else None
    if not path or not path.is_file():
        raise ValueError("photo")
    return path


def cat_preview(db, token, photo_id):
    return {"image": webp_data(_cat_preview_path(db, token, photo_id))}


def read_cat_media(db, token, photo_id, *, preview=False):
    # Reuse the approved-photo and active-device rules of the v1 operation.
    path = (_cat_preview_path if preview else _cat_original_path)(db, token, photo_id)
    # Open after visibility checks, keep the same file descriptor through response/close.
    return mimi_native_api.PrivateMedia(path)


def invalidate_browse(photo_id):
    for folder in ("browse", "grid", "view"):
        for suffix in (".jpg", ".webp"):
            try:
                (CAT_DIR / folder / (photo_id + suffix)).unlink()
            except OSError:
                pass


def save_import_preview(db, data):
    from PIL import Image
    photo_id = data.get("photo_id")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        raise ValueError("photo")
    preview = data.get("preview")
    thumb = data.get("thumb")
    if not isinstance(preview, str) or not preview.startswith("data:image/jpeg"):
        raise ValueError("preview")
    try:
        preview_raw = base64.b64decode(preview.split(",", 1)[1], validate=True)
        Image.open(io.BytesIO(preview_raw)).verify()
        if not (200 <= len(preview_raw) <= 4 * 1024 * 1024):
            raise ValueError("preview")
        thumb_raw = None
        if isinstance(thumb, str) and thumb.startswith("data:image/jpeg"):
            thumb_raw = base64.b64decode(thumb.split(",", 1)[1], validate=True)
            Image.open(io.BytesIO(thumb_raw)).verify()
            if not 200 <= len(thumb_raw) <= 2 * 1024 * 1024:
                thumb_raw = None
    except Exception:
        raise ValueError("preview")
    db.execute("BEGIN IMMEDIATE")
    if not db.execute("SELECT 1 FROM cat_photos WHERE photo_id=? AND status='approved'",
                      (photo_id,)).fetchone():
        raise ValueError("photo")
    (CAT_DIR / "thumb").mkdir(parents=True, exist_ok=True)
    thumb_path = CAT_DIR / "thumb" / (photo_id + ".jpg")
    if thumb_raw:
        thumb_path.write_bytes(thumb_raw)
    if not thumb_path.is_file():
        from PIL import Image, ImageOps
        image = Image.open(io.BytesIO(preview_raw)).convert("RGB")
        image.thumbnail((600, 600), getattr(Image, "Resampling", Image).LANCZOS)
        image.save(thumb_path, "JPEG", quality=88, optimize=True)
    revision = versioned_asset(thumb_path, "view", photo_id)
    db.execute("UPDATE cat_photos SET preview_path=NULL,thumb_path=?,thumb_revision=? WHERE photo_id=?",
               (str(thumb_path), revision, photo_id))
    return {"photo_id": photo_id, "status": "preview"}


def photo_file_candidates(photo_id, recorded_paths=()):
    base = CAT_DIR.resolve()
    paths = set()
    for value in recorded_paths:
        if value:
            path = Path(value).absolute()
            if path.resolve().is_relative_to(base):
                paths.add(path)

    filename = re.compile(rf"{photo_id}(?:\.(?:[a-f0-9]{{16}}|[a-f0-9]{{64}}))?\.(?:jpg|jpeg|webp)")
    folders = ("original", "thumb", "preview", "grid", "view", "browse", "pending/view", "pending/browse")
    for name in folders:
        folder = base / name
        if folder.resolve().is_relative_to(base):
            paths.update(path for path in folder.glob(f"{photo_id}.*") if filename.fullmatch(path.name))

    return paths


def remove_photo_files(photo_id, recorded_paths=()):
    # Compensation for a failed upload: these are unpublished, fresh random-ID files.
    for path in photo_file_candidates(photo_id, recorded_paths):
        path.unlink(missing_ok=True)


def media_stamp(path):
    stat = path.stat()
    return ":".join(str(v) for v in (stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtime_ns))


def enqueue_media(db, photo_id, recorded):
    base = CAT_DIR.resolve()
    for path in photo_file_candidates(photo_id, recorded):
        if path.is_symlink() or not path.resolve().is_relative_to(base):
            continue
        try:
            stamp = media_stamp(path)
        except FileNotFoundError:
            continue
        db.execute("INSERT OR REPLACE INTO media_cleanup(path,photo_id,stamp,next_try) VALUES(?,?,?,0)",
                   (str(path.resolve().relative_to(base)), photo_id, stamp))
    if isinstance(db, CampusConnection):
        db.cleanup_after_commit = True


_cleanup_lock = threading.Lock()
_cleanup_timer = None


def schedule_media_cleanup(delay=60):
    global _cleanup_timer
    with _cleanup_lock:
        if _cleanup_timer is not None:
            return
        def run():
            global _cleanup_timer
            with _cleanup_lock:
                _cleanup_timer = None
            try:
                with database() as db:
                    drain_media_cleanup(db)
            except (OSError, sqlite3.Error):
                schedule_media_cleanup()
        _cleanup_timer = threading.Timer(delay, run)
        _cleanup_timer.daemon = True
        _cleanup_timer.start()


def drain_media_cleanup(db):
    now, base = int(time.time()), CAT_DIR.resolve()
    # The write lock prevents a concurrent publish from reusing a path between check and unlink.
    db.execute("BEGIN IMMEDIATE")
    try:
        jobs = db.execute("SELECT path,photo_id,stamp FROM media_cleanup WHERE next_try<=? ORDER BY rowid LIMIT 32", (now,)).fetchall()
        live = set()
        if jobs:
            for row in db.execute("SELECT original_path,thumb_path,preview_path FROM cat_photos "
                                  "UNION ALL SELECT cover_path,NULL,NULL FROM cats WHERE cover_path IS NOT NULL"):
                live.update(Path(p).resolve() for p in row if p)
        for rel, pid, stamp in jobs:
            candidate = base / rel
            try:
                safe = not candidate.is_symlink() and candidate.resolve().is_relative_to(base)
                reused = db.execute("SELECT 1 FROM cat_photos WHERE photo_id=?", (pid,)).fetchone()
                if safe and not reused and candidate.resolve() not in live and media_stamp(candidate) == stamp:
                    candidate.unlink()
            except FileNotFoundError:
                pass
            except OSError:
                db.execute("UPDATE media_cleanup SET next_try=? WHERE path=?", (now+60,rel))
                continue
            db.execute("DELETE FROM media_cleanup WHERE path=?", (rel,))
        pending = db.execute("SELECT MIN(next_try) FROM media_cleanup").fetchone()[0]
        db.commit()
    except BaseException:
        db.rollback()
        raise
    if pending is not None:
        schedule_media_cleanup(max(1, min(60,pending-now)))



def suggest_photo_tag(db, token, photo_id, cat_id, mark):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    identity.lock_write(db, digest)
    if not db.execute("SELECT 1 FROM cat_gallery_members WHERE photo_id=?", (photo_id,)).fetchone():
        raise ValueError("photo")
    if (not isinstance(cat_id, str) or cat_id.startswith("cat-multi") or
            not db.execute("SELECT 1 FROM cats WHERE cat_id=?", (cat_id,)).fetchone()):
        raise ValueError("cat")
    if db.execute("SELECT 1 FROM cat_gallery_members WHERE photo_id=? AND cat_id=?", (photo_id, cat_id)).fetchone():
        raise ValueError("already identified")
    old = db.execute("SELECT tag_id,status FROM cat_photo_tags WHERE photo_id=? AND cat_id=?",
                     (photo_id, cat_id)).fetchone()
    if old and old[1] == "pending":
        return {"status": "pending", "task_id": old[0]}
    if db.execute("SELECT COUNT(*) FROM cat_photo_tags WHERE photo_id=? AND status IN ('approved','pending')",
                  (photo_id,)).fetchone()[0] >= 8:
        raise ValueError("too many identities")
    if old:
        db.execute("DELETE FROM cat_photo_tags WHERE tag_id=?", (old[0],))
    return {"status": "pending", "task_id": add_photo_tag(db, photo_id, cat_id, digest, mark)}


def photo_identity_revision(cat_ids, unknown_cats):
    content = json.dumps((sorted(cat_ids), unknown_cats), separators=(",", ":"))
    return hashlib.sha256(content.encode("utf-8")).hexdigest()[:24]


def manage_photo_identities(db, token, photo_id, cat_ids=None, unknown_cats=False, version=None):
    digest, _code, role, status = register_device(db, token)
    if status != "active" or role != "admin":
        raise ValueError("admin")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        raise ValueError("photo")
    if cat_ids is None:
        db.execute("BEGIN")
    else:
        identity.lock_write(db, digest)
    row = db.execute("SELECT unknown_cats FROM cat_photos WHERE photo_id=? AND status='approved'",
                     (photo_id,)).fetchone()
    if not row:
        raise ValueError("photo")
    original_ids = [row[0] for row in db.execute(
        "SELECT cat_id FROM cat_gallery_members WHERE photo_id=? ORDER BY cat_id", (photo_id,))]
    current_unknown = bool(row[0])
    current_version = photo_identity_revision(original_ids, current_unknown)
    if cat_ids is None:
        return {"cat_ids": original_ids, "unknown_cats": current_unknown, "version": current_version}
    if version != current_version:
        return {"conflict": True}
    if (not isinstance(cat_ids, list) or not 1 <= len(cat_ids) <= 8 or
            any(not isinstance(cat_id, str) or cat_id.startswith("cat-multi") for cat_id in cat_ids)
            or len(set(cat_ids)) != len(cat_ids)):
        raise ValueError("photo cats")
    for cat_id in cat_ids:
        if not db.execute("SELECT 1 FROM cats WHERE cat_id=?", (cat_id,)).fetchone():
            raise ValueError("cat")
    if set(cat_ids) != set(original_ids) or current_unknown != unknown_cats:
        for cat_id in cat_ids:
            existing = db.execute("SELECT tag_id,status FROM cat_photo_tags WHERE photo_id=? AND cat_id=?",
                                  (photo_id, cat_id)).fetchone()
            if not existing:
                add_photo_tag(db, photo_id, cat_id, digest, {}, approved=True)
            elif existing[1] != "approved":
                db.execute("UPDATE cat_photo_tags SET status='approved' WHERE tag_id=?", (existing[0],))
                db.execute("UPDATE review_tasks SET status='approved',decided_at=? "
                           "WHERE target_type='tag' AND target_id=? AND status='pending'",
                           (iso_now(), existing[0]))
        for cat_id in set(original_ids) - set(cat_ids):
            db.execute("UPDATE cat_photo_tags SET status='removed' WHERE photo_id=? AND cat_id=? AND status='approved'",
                       (photo_id, cat_id))
        db.execute("UPDATE cat_photos SET group_photo=1,unknown_cats=? WHERE photo_id=?", (unknown_cats, photo_id))
    return {"cat_ids": cat_ids, "unknown_cats": unknown_cats,
            "version": photo_identity_revision(cat_ids, unknown_cats)}


def remove_gallery_photo(db, photo_id, cat_id):
    if not db.execute("SELECT 1 FROM cat_gallery_members WHERE photo_id=? AND cat_id=?", (photo_id, cat_id)).fetchone():
        return False
    removed = db.execute("UPDATE cat_photo_tags SET status='removed' WHERE photo_id=? AND cat_id=? AND status='approved'",
                         (photo_id, cat_id)).rowcount
    if not removed:
        db.execute("UPDATE cat_photos SET group_photo=1 WHERE photo_id=? AND cat_id=?", (photo_id, cat_id))
        db.execute("UPDATE cats SET gallery_revision=gallery_revision+1 WHERE cat_id=?", (cat_id,))
        db.execute("UPDATE catalog_state SET revision=revision+1 WHERE id=1")
    return True


def delete_cat_photo(db, token, photo_id, privileged=False, cat_id=None):
    if not privileged:
        _digest, _code, role, status = register_device(db, token)
        if status != "active" or role != "admin":
            raise ValueError("admin")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        raise ValueError("photo")
    if privileged:
        db.execute("BEGIN IMMEDIATE")
    else:
        identity.lock_write(db, _digest)
    if cat_id is not None:
        if not isinstance(cat_id, str) or not remove_gallery_photo(db, photo_id, cat_id):
            raise ValueError("photo association")
        return {"removed": True, "photo_id": photo_id}
    row = db.execute("SELECT original_path,thumb_path,preview_path FROM cat_photos WHERE photo_id=?",
                     (photo_id,)).fetchone()
    if not row:
        raise ValueError("photo")
    delete_photo_review_tasks(db, photo_id)
    db.execute("DELETE FROM cat_photo_tags WHERE photo_id=?", (photo_id,))
    db.execute("DELETE FROM cat_photos WHERE photo_id=?", (photo_id,))
    db.execute("DELETE FROM cat_photo_likes WHERE photo_id=?", (photo_id,))
    enqueue_media(db, photo_id, row)
    return {"deleted": True, "photo_id": photo_id}


def save_cat_cover(db, token, cat_id, image_value):
    _digest, _code, role, status = register_device(db, token)
    if status != "active" or role != "admin":
        raise ValueError("admin")
    if not isinstance(cat_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id):
        raise ValueError("cat")
    if not db.execute("SELECT 1 FROM cats WHERE cat_id=?", (cat_id,)).fetchone():
        raise ValueError("cat")
    if not isinstance(image_value, str) or not image_value.startswith("data:image/jpeg"):
        raise ValueError("image")
    try:
        raw = base64.b64decode(image_value.split(",", 1)[1], validate=True)
        from PIL import Image
        image = Image.open(io.BytesIO(raw)).convert("RGB")
        if image.width < 120 or image.height < 120 or image.width > 1200 or image.height > 1200:
            raise ValueError("image")
        image = image.resize((600, 600), getattr(Image, "Resampling", Image).LANCZOS)
        source = io.BytesIO()
        image.save(source, "JPEG", quality=88, optimize=True)
        original = source.getvalue()
        folder = CAT_DIR / "cover-sources"
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / f"{cat_id}.{hashlib.sha256(original).hexdigest()}.jpg"
        path.write_bytes(original)
    except Exception:
        raise ValueError("image")
    cover_revision = versioned_asset(path, "covers", cat_id)
    identity.lock_write(db, _digest)
    old_cover = db.execute("SELECT cover_path FROM cats WHERE cat_id=?", (cat_id,)).fetchone()
    db.execute("UPDATE cats SET cover_path=?,cover_revision=? WHERE cat_id=?", (str(path), cover_revision, cat_id))
    log_cat_change(db, cat_id, "cover", old_cover[0] if old_cover else "", str(path), "admin", _digest)
    invalidate_cover(cat_id)
    return {"cat_id": cat_id, "cover": thumb_data(path)}


def toggle_cat_like(db, token, photo_id):
    return _write_cat_like(db, token, photo_id, None)


def set_cat_like(db, token, photo_id, liked):
    if type(liked) is not bool:
        raise ValueError("liked")
    return _write_cat_like(db, token, photo_id, liked)


def _write_cat_like(db, token, photo_id, wanted):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(photo_id, str) or not re.fullmatch(r"[a-f0-9]{32}", photo_id):
        raise ValueError("photo")
    identity.lock_write(db, digest)
    if not db.execute("SELECT 1 FROM cat_photos WHERE photo_id=? AND status='approved'",
                      (photo_id,)).fetchone():
        raise ValueError("photo")
    liked = db.execute("SELECT 1 FROM cat_photo_likes WHERE photo_id=? AND device_hash=?",
                       (photo_id, digest)).fetchone() is not None
    target = not liked if wanted is None else wanted
    if liked and not target:
        db.execute("DELETE FROM cat_photo_likes WHERE photo_id=? AND device_hash=?", (photo_id, digest))
    elif target and not liked:
        db.execute("INSERT INTO cat_photo_likes(photo_id,device_hash,created_at) VALUES (?,?,?)",
                   (photo_id, digest, iso_now("microseconds")))
    count = db.execute("SELECT COUNT(*) FROM cat_photo_likes WHERE photo_id=?", (photo_id,)).fetchone()[0]
    return {"photo_id": photo_id, "liked": target, "likes": count}


def _gallery_snapshot(db, key):
    # Use catalog revision as well as the cat revision in the key: changing a
    # note or a co-tagged cat's name can change the payload without changing the cursor.
    _, cat_id, before, limit = key
    with _gallery_cache_lock:
        if key in _gallery_cache:
            _gallery_cache.move_to_end(key)
            return _gallery_cache[key]
        params = [cat_id]
        cursor = ""
        if before is not None:
            params.extend(before.split("|"))
            cursor = " AND (COALESCE(p.reviewed_at,''),p.photo_id)<(?,?)"
        total = db.execute("SELECT COUNT(*) FROM cat_gallery_members WHERE cat_id=?",
                           (cat_id,)).fetchone()[0]
        rows = db.execute(
            "SELECT p.photo_id,p.caption,p.thumb_revision,p.browse_revision,COALESCE(p.reviewed_at,'') "
            "FROM cat_gallery_members m JOIN cat_photos p USING(photo_id) WHERE m.cat_id=?" + cursor +
            " ORDER BY COALESCE(p.reviewed_at,'') DESC,p.photo_id DESC LIMIT ?", (*params, limit + 1)).fetchall()
        note = db.execute("SELECT text FROM cat_notes WHERE cat_id=?", (cat_id,)).fetchone()
        page = tuple(rows[:limit])
        identities = {}
        unknown = {}
        if page:
            ids = [row[0] for row in page]
            placeholders = ",".join("?" for _ in ids)
            for photo_id, marked_cat, name, x, y, unknown_cats in db.execute(
                    "SELECT m.photo_id,m.cat_id,c.name,t.x,t.y,p.unknown_cats FROM cat_gallery_members m "
                    "JOIN cats c USING(cat_id) JOIN cat_photos p USING(photo_id) "
                    "LEFT JOIN cat_photo_tags t ON t.photo_id=m.photo_id AND t.cat_id=m.cat_id "
                    f"WHERE m.photo_id IN ({placeholders}) ORDER BY c.name", ids):
                identities.setdefault(photo_id, []).append({"cat_id": marked_cat, "name": name, "x": x, "y": y})
                unknown[photo_id] = bool(unknown_cats)
        next_cursor = f"{page[-1][4]}|{page[-1][0]}" if len(rows) > limit else None
        result = (page, note[0] if note else "", total, next_cursor, identities, unknown)
        _gallery_cache[key] = result
        if len(_gallery_cache) > _GALLERY_CACHE_LIMIT:
            _gallery_cache.popitem(last=False)
        return result


def cat_gallery(db, token, cat_id, before=None, limit=6, revision=None, *, require_cat=False):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(cat_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id):
        raise ValueError("cat")
    if type(limit) is not int or not 1 <= limit <= 24:
        raise ValueError("limit")
    db.execute("BEGIN")
    global_revision, gallery_revision = db.execute(
        "SELECT revision,(SELECT gallery_revision FROM cats WHERE cat_id=?) FROM catalog_state WHERE id=1",
        (cat_id,)).fetchone()
    if require_cat and gallery_revision is None:
        raise ValueError("not found")
    photo_revision = str(gallery_revision) if gallery_revision is not None else ""
    if revision != photo_revision:
        before = None
    if before is not None and (not isinstance(before, str) or
                               not re.fullmatch(r"[0-9T:+.Z-]{0,40}\|[a-f0-9]{32}", before)):
        raise ValueError("cursor")
    page, note, total, next_cursor, identities, unknown = _gallery_snapshot(
        db, (global_revision, cat_id, before, limit))
    likes_by_id = {}
    if page:
        ids = [row[0] for row in page]
        placeholders = ",".join("?" for _ in ids)
        # Both live counts and the requesting device's like are read at once.
        # Never cache or share the per-device "liked" value.
        likes_by_id = {photo: (count, bool(liked)) for photo, count, liked in db.execute(
            "SELECT photo_id,COUNT(*),MAX(device_hash=?) FROM cat_photo_likes "
            f"WHERE photo_id IN ({placeholders}) GROUP BY photo_id", (digest, *ids))}
    db.commit()
    photos = []
    for photo_id, caption, thumb, browse, _stamp in page:
        likes, liked = likes_by_id.get(photo_id, (0, False))
        photos.append({"photo_id": photo_id, "thumb": asset_url("view", photo_id, thumb),
                       "browse": asset_url("browse", photo_id, browse), "caption": caption,
                       "likes": likes, "liked": liked,
                       "identities": [dict(item) for item in identities.get(photo_id, ())],
                       "unknown_cats": unknown.get(photo_id, False)})
    return {"photos": photos, "note": note, "total": total,
            "append": before is not None, "next_cursor": next_cursor, "photo_revision": photo_revision}


def note_basis(db, cat_id):
    row = db.execute("SELECT text,updated_at FROM cat_notes WHERE cat_id=?", (cat_id,)).fetchone()
    return hashlib.sha256(json.dumps(row, ensure_ascii=False).encode()).hexdigest()


def save_note_revision(db, token, cat_id, cat_name, text):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(cat_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", cat_id):
        raise ValueError("cat")
    if not isinstance(text, str):
        raise ValueError("text")
    text = text.strip()
    if not 1 <= len(text) <= 1200:
        raise ValueError("text")
    identity.lock_write(db, digest)
    if not db.execute("SELECT 1 FROM cats WHERE cat_id=?", (cat_id,)).fetchone():
        db.execute("INSERT INTO cats(cat_id,name,status,created_at) VALUES(?,?,?,?)",
                   (cat_id, str(cat_name or cat_id)[:60], "pending", iso_now()))
    revision_id = secrets.token_hex(16)
    task_id = secrets.token_hex(16)
    stamp = iso_now()
    db.execute("INSERT INTO cat_note_revisions(revision_id,cat_id,text,device_hash,status,created_at) "
               "VALUES(?,?,?,?,?,?)", (revision_id, cat_id, text, digest, "pending", stamp))
    db.execute("INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) "
               "VALUES(?,?,?,?,?,?,?)", (task_id, "note", revision_id, cat_id, "pending", 3, stamp))
    db.execute("INSERT INTO note_review_basis(task_id,basis) VALUES(?,?)", (task_id, note_basis(db,cat_id)))
    return {"status": "pending", "revision_id": revision_id, "task_id": task_id}


def save_appeal(db, token, target_type, target_id, reason_type, detail="", contact="",
                suggest_name="", suggest_status="", photo_cat_id=None):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if target_type not in ("cat", "photo", "note") or not isinstance(target_id, str) or not re.fullmatch(
            r"[A-Za-z0-9_-]{1,64}", target_id):
        raise ValueError("target")
    if reason_type not in ("name", "photo", "status", "duplicate", "copyright", "other"):
        raise ValueError("reason")
    suggest_name = str(suggest_name or "").strip()[:60]
    suggest_status = str(suggest_status or "").strip()
    if suggest_status and suggest_status not in ("campus", "adopted", "missing", "pending", "deceased"):
        raise ValueError("status")
    identity.lock_write(db, digest)
    if target_type == "photo":
        if photo_cat_id is None:
            row = db.execute("SELECT cat_id FROM cat_gallery_members WHERE photo_id=? LIMIT 1", (target_id,)).fetchone()
        else:
            row = db.execute("SELECT cat_id FROM cat_gallery_members WHERE photo_id=? AND cat_id=?",
                             (target_id, photo_cat_id)).fetchone()
        cat_id = row[0] if row else ""
    elif target_type == "note":
        row = db.execute("SELECT cat_id FROM cat_note_revisions WHERE revision_id=?", (target_id,)).fetchone()
        cat_id = row[0] if row else ""
    else:
        cat_id = target_id
    if not cat_id or not db.execute("SELECT 1 FROM cats WHERE cat_id=?", (cat_id,)).fetchone():
        raise ValueError("target")
    detail = str(detail or "").strip()[:800]
    contact = str(contact or "").strip()[:120]
    ticket = secrets.token_hex(8).upper()
    task_id = secrets.token_hex(16)
    stamp = iso_now()
    db.execute("INSERT INTO appeals(appeal_id,target_type,target_id,reason_type,detail,contact,"
               "suggest_name,suggest_status,device_hash,status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
               (ticket, target_type, target_id, reason_type, detail, contact, suggest_name,
                suggest_status, digest, "pending", stamp))
    db.execute("INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) "
               "VALUES(?,?,?,?,?,?,?)", (task_id, "appeal", ticket, cat_id, "pending", 5, stamp))
    return {"ticket": ticket, "task_id": task_id, "status": "pending"}


def cancel_appeal(db, token, ticket):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(ticket, str) or not re.fullmatch(r"[A-F0-9]{16}", ticket):
        raise ValueError("ticket")
    identity.lock_write(db, digest)
    row = db.execute("SELECT status FROM appeals WHERE appeal_id=? AND device_hash=?",
                     (ticket, digest)).fetchone()
    if not row:
        raise ValueError("not found")
    if row[0] != "pending":
        raise ValueError("processed")
    db.execute("DELETE FROM review_votes WHERE task_id IN "
               "(SELECT task_id FROM review_tasks WHERE target_type='appeal' AND target_id=?)", (ticket,))
    db.execute("DELETE FROM review_tasks WHERE target_type='appeal' AND target_id=?", (ticket,))
    db.execute("DELETE FROM appeals WHERE appeal_id=? AND device_hash=? AND status='pending'",
               (ticket, digest))
    return {"accepted": True, "cancelled": True}


def review_thumbnail(photo_id, revision, legacy_path):
    if not legacy_path:
        return ""
    return asset_url("view", photo_id, revision) or thumb_data(legacy_path)


def review_reference_page(db, cat_id, offset=0):
    total = db.execute("SELECT COUNT(*) FROM cat_gallery_members WHERE cat_id=?",
                       (cat_id,)).fetchone()[0]
    rows = db.execute(
        "SELECT p.photo_id,p.thumb_revision,p.thumb_path FROM cat_gallery_members m "
        "JOIN cat_photos p USING(photo_id) WHERE m.cat_id=? "
        "ORDER BY p.reviewed_at DESC,p.photo_id DESC LIMIT 6 OFFSET ?", (cat_id, offset)).fetchall()
    references = [{"photo_id": photo_id, "thumb": review_thumbnail(photo_id, revision, path)}
                  for photo_id, revision, path in rows]
    return references, total


def next_review(db, token, kind=None, viewed=None):
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    kinds = ("photo", "note", "appeal")
    if kind is not None and kind not in (*kinds, "overview"):
        raise ValueError("review kind")
    excluded = []
    if kind is not None and viewed is not None:
        if not isinstance(viewed, list) or len(viewed) > 100 or any(
                not isinstance(item, str) or not re.fullmatch(r"[a-f0-9]{32}", item) for item in viewed):
            raise ValueError("viewed tasks")
        excluded = viewed
    skip_viewed = " AND t.task_id NOT IN (" + ",".join("?" for _ in excluded) + ") " if excluded else ""
    if kind is not None:
        db.execute("BEGIN")
        category = "CASE WHEN t.target_type='tag' THEN 'photo' ELSE t.target_type END"
        eligible = (
            " FROM review_tasks t JOIN cats c ON c.cat_id=t.claimed_cat_id "
            "WHERE t.status='pending' AND NOT EXISTS (SELECT 1 FROM review_votes v "
            "WHERE v.task_id=t.task_id AND v.device_hash=?) " + skip_viewed
        )
        if kind == "overview":
            groups = {key: {"count": 0, "names": []} for key in kinds}
            for key, count in db.execute(f"SELECT {category},COUNT(*)" + eligible + "GROUP BY 1", (digest, *excluded)):
                if key in groups:
                    names = db.execute("SELECT c.name" + eligible + f"AND ({category})=? "
                                       "ORDER BY t.created_at,t.task_id LIMIT 3", (digest, *excluded, key))
                    groups[key] = {"count": count, "names": [row[0] for row in names]}
            return {"groups": groups}
        pending = db.execute("SELECT COUNT(*)" + eligible + f"AND ({category})=?", (digest, *excluded, kind)).fetchone()[0]
    else:
        pending = db.execute("SELECT COUNT(*) FROM review_tasks WHERE status='pending' AND target_type!='tag'").fetchone()[0]
    if kind in (None, "photo"):
        row = db.execute(
            "SELECT t.task_id,t.claimed_cat_id,t.votes_for,t.votes_against,t.votes_skip,t.quorum,"
            "p.photo_id,p.thumb_path,c.name,CASE WHEN m.device_hash=? THEN 1 ELSE 0 END,"
            "m.x,m.y,p.thumb_revision,t.target_type "
            "FROM review_tasks t JOIN review_photo_targets m ON m.target_id=t.target_id AND m.kind=t.target_type "
            "JOIN cat_photos p ON p.photo_id=m.photo_id JOIN cats c ON c.cat_id=t.claimed_cat_id "
            "WHERE t.status='pending' AND (t.target_type='photo' OR (t.target_type='tag' AND ?)) "
            "AND NOT EXISTS(SELECT 1 FROM review_votes v WHERE v.task_id=t.task_id AND v.device_hash=?) "
            + skip_viewed + "ORDER BY CASE WHEN m.device_hash=? THEN 1 ELSE 0 END,t.created_at,t.task_id LIMIT 1",
            (digest, kind == "photo", digest, *excluded, digest)).fetchone()
        if row:
            references, reference_total = review_reference_page(db, row[1])
            thumb = thumb_data(row[7])
            if kind == "photo":
                thumb = (asset_url("view", row[6], row[12]) or
                         (webp_data(CAT_DIR / "pending" / "view" / f"{row[6]}.{row[12]}.webp") if row[12] else "")
                         or thumb)
            return {"task": {"kind": "photo", "task_id": row[0], "cat_id": row[1],
                             "votes_for": row[2], "votes_against": row[3], "votes_skip": row[4],
                             "quorum": row[5], "photo_id": row[6], "cat_name": row[8],
                             "own": bool(row[9]), "thumb": thumb,
                             "mark": {"x": row[10], "y": row[11]} if row[10] is not None else None,
                             "references": references, "reference_total": reference_total}, "pending": pending}
    if kind in (None, "note"):
        note = db.execute(
            "SELECT t.task_id,t.claimed_cat_id,t.votes_for,t.votes_against,t.votes_skip,t.quorum,"
            "r.revision_id,r.text,c.name,COALESCE((SELECT text FROM cat_notes WHERE cat_id=t.claimed_cat_id),''),"
            "CASE WHEN r.device_hash=? THEN 1 ELSE 0 END "
            "FROM review_tasks t JOIN cat_note_revisions r ON r.revision_id=t.target_id "
            "JOIN cats c ON c.cat_id=t.claimed_cat_id "
            "WHERE t.status='pending' AND t.target_type='note' "
            "AND NOT EXISTS(SELECT 1 FROM review_votes v WHERE v.task_id=t.task_id AND v.device_hash=?) "
            + skip_viewed + "ORDER BY CASE WHEN r.device_hash=? THEN 1 ELSE 0 END,t.created_at LIMIT 1",
            (digest, digest, *excluded, digest)).fetchone()
        if note:
            return {"task": {"kind": "note", "task_id": note[0], "cat_id": note[1],
                             "votes_for": note[2], "votes_against": note[3], "votes_skip": note[4],
                             "quorum": note[5], "revision_id": note[6], "cat_name": note[8],
                             "own": bool(note[10]), "text": note[7], "old_text": note[9], "thumb": "",
                             "recheck": bool(db.execute("SELECT 1 FROM note_review_basis WHERE task_id=? AND recheck=1",
                                                        (note[0],)).fetchone()),
                             "references": []}, "pending": pending}
    if kind not in (None, "appeal"):
        return {"task": None, "pending": pending}
    appeal = db.execute(
        "SELECT t.task_id,t.claimed_cat_id,t.votes_for,t.votes_against,t.votes_skip,t.quorum,"
        "a.appeal_id,a.target_type,a.target_id,a.reason_type,a.detail,c.name,"
        "CASE WHEN a.device_hash=? THEN 1 ELSE 0 END,"
        "p.thumb_path,p.thumb_revision,a.suggest_name,a.suggest_status,c.status "
        "FROM review_tasks t JOIN appeals a ON a.appeal_id=t.target_id "
        "JOIN cats c ON c.cat_id=t.claimed_cat_id "
        "LEFT JOIN cat_photos p ON a.target_type='photo' AND p.photo_id=a.target_id "
        "WHERE t.status='pending' AND t.target_type='appeal' "
        "AND NOT EXISTS(SELECT 1 FROM review_votes v WHERE v.task_id=t.task_id AND v.device_hash=?) "
        + skip_viewed + "ORDER BY CASE WHEN a.device_hash=? THEN 1 ELSE 0 END,t.created_at LIMIT 1",
        (digest, digest, *excluded, digest)).fetchone()
    if not appeal:
        return {"task": None, "pending": pending}
    references, reference_total = review_reference_page(db, appeal[1]) if appeal[7] == "photo" else ([], 0)
    return {"task": {"kind": "appeal", "task_id": appeal[0], "cat_id": appeal[1],
                     "votes_for": appeal[2], "votes_against": appeal[3], "votes_skip": appeal[4],
                     "quorum": appeal[5], "appeal_id": appeal[6], "target_type": appeal[7],
                     "target_id": appeal[8], "reason_type": appeal[9], "detail": appeal[10],
                     "cat_name": appeal[11], "own": bool(appeal[12]),
                     "thumb": review_thumbnail(appeal[8], appeal[14], appeal[13]),
                     "suggest_name": appeal[15] or "", "suggest_status": appeal[16] or "",
                     "old_status": appeal[17],
                     "references": references, "reference_total": reference_total}, "pending": pending}


def review_references(db, token, task_id, offset=0):
    _digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    if not isinstance(task_id, str) or not re.fullmatch(r"[a-f0-9]{32}", task_id):
        raise ValueError("task")
    task = db.execute("SELECT claimed_cat_id FROM review_tasks WHERE task_id=?", (task_id,)).fetchone()
    if not task:
        raise ValueError("task")
    try:
        offset = max(0, min(int(offset or 0), 2**31 - 1))
    except (OverflowError, TypeError, ValueError):
        offset = 0
    references, total = review_reference_page(db, task[0], offset)
    return {"references": references, "total": total, "offset": offset + len(references)}


def log_cat_change(db, cat_id, field, old_value, new_value, source, actor=""):
    db.execute("INSERT INTO cat_change_log(cat_id,field,old_value,new_value,source,actor,created_at) "
               "VALUES(?,?,?,?,?,?,?)",
               (cat_id, field, str(old_value or ""), str(new_value or ""), source, actor, iso_now()))


def apply_appeal_changes(db, ticket):
    row = db.execute("SELECT target_type,target_id,suggest_name,suggest_status "
                     "FROM appeals WHERE appeal_id=?", (ticket,)).fetchone()
    if not row:
        return
    target_type, target_id, suggest_name, suggest_status = row
    if target_type == "photo":
        photo = db.execute("SELECT claimed_cat_id FROM review_tasks WHERE target_type='appeal' AND target_id=?",
                           (ticket,)).fetchone()
        cat_id = photo[0] if photo else ""
    elif target_type == "note":
        note = db.execute("SELECT cat_id FROM cat_note_revisions WHERE revision_id=?", (target_id,)).fetchone()
        cat_id = note[0] if note else ""
    else:
        cat_id = target_id
    cat = db.execute("SELECT name,status,cover_path FROM cats WHERE cat_id=?", (cat_id,)).fetchone()
    if not cat:
        return
    source = "appeal:" + ticket
    if suggest_name and suggest_name != cat[0]:
        db.execute("UPDATE cats SET name=? WHERE cat_id=?", (suggest_name, cat_id))
        log_cat_change(db, cat_id, "name", cat[0], suggest_name, source, "public-review")
    if suggest_status and suggest_status != cat[1]:
        db.execute("UPDATE cats SET status=? WHERE cat_id=?", (suggest_status, cat_id))
        log_cat_change(db, cat_id, "status", cat[1], suggest_status, source, "public-review")
    if target_type == "photo":
        if remove_gallery_photo(db, target_id, cat_id):
            log_cat_change(db, cat_id, "photo_removed", target_id, "", source, "public-review")
        if cat[2]:
            db.execute("UPDATE cats SET cover_path=NULL,cover_revision='' WHERE cat_id=?", (cat_id,))
            log_cat_change(db, cat_id, "cover", cat[2], "", source, "public-review")


def approve_photo(db, photo_id):
    photo = db.execute("SELECT original_path,thumb_revision,browse_revision FROM cat_photos WHERE photo_id=?",
                       (photo_id,)).fetchone()
    if not photo:
        raise ValueError("photo")
    assets = photo[1:]
    if not all(revision and (CAT_DIR / "pending" / kind / f"{photo_id}.{revision}.webp").is_file()
               for kind, revision in zip(("view", "browse"), assets)):
        assets = photo_assets(photo[0], photo_id, private=True)
    publish_review_assets(photo_id, assets)
    db.execute("UPDATE cat_photos SET status='approved',reviewed_at=?,thumb_revision=?,browse_revision=? WHERE photo_id=?",
               (iso_now(), *assets, photo_id))


def vote_review(db, token, task_id, vote):
    if not isinstance(task_id, str) or not re.fullmatch(r"[a-f0-9]{32}", task_id):
        raise ValueError("task")
    if vote not in ("yes", "no", "skip"):
        raise ValueError("vote")
    digest, _code, _role, status = register_device(db, token)
    if status != "active":
        raise ValueError("device blocked")
    identity.lock_write(db, digest)
    task = db.execute("SELECT status,target_id,target_type "
                      "FROM review_tasks WHERE task_id=?", (task_id,)).fetchone()
    if not task or task[0] != "pending":
        raise ValueError("task closed")
    owner_row = None
    if task[2] in ("photo", "tag"):
        owner_row = db.execute("SELECT device_hash FROM review_photo_targets WHERE kind=? AND target_id=?",
                               (task[2], task[1])).fetchone()
    elif task[2] == "note":
        owner_row = db.execute("SELECT device_hash FROM cat_note_revisions WHERE revision_id=?",
                               (task[1],)).fetchone()
    elif task[2] == "appeal":
        owner_row = db.execute("SELECT device_hash FROM appeals WHERE appeal_id=?", (task[1],)).fetchone()
    if owner_row and owner_row[0] == digest:
        raise ValueError("own review")
    if task[2] == "note":
        proposal = db.execute("SELECT cat_id FROM cat_note_revisions WHERE revision_id=?", (task[1],)).fetchone()
        if not proposal:
            raise ValueError("task closed")
        head = note_basis(db, proposal[0])
        basis = db.execute("SELECT basis FROM note_review_basis WHERE task_id=?", (task_id,)).fetchone()
        if not basis or head != basis[0]:
            # Keep prior task and its votes for history; no vote on a stale comparison counts.
            replacement, stamp = secrets.token_hex(16), iso_now()
            quorum = db.execute("SELECT quorum FROM review_tasks WHERE task_id=?", (task_id,)).fetchone()[0]
            db.execute("UPDATE review_tasks SET status='superseded',decided_at=? WHERE task_id=?", (stamp,task_id))
            db.execute("INSERT INTO review_tasks(task_id,target_type,target_id,claimed_cat_id,status,quorum,created_at) "
                       "VALUES(?, 'note', ?, ?, 'pending', ?, ?)", (replacement,task[1],proposal[0],quorum,stamp))
            db.execute("INSERT INTO note_review_basis VALUES(?,?,1)", (replacement,head))
            return {"decision":"pending","votes_for":0,"votes_against":0,"votes_skip":0,
                    "quorum":quorum,"kind":"note","requeued":True,"task_id":replacement}
    try:
        db.execute("INSERT INTO review_votes(task_id,device_hash,vote,created_at) VALUES(?,?,?,?)",
                   (task_id, digest, vote, iso_now()))
    except sqlite3.IntegrityError:
        raise ValueError("already voted")
    col = {"yes": "votes_for", "no": "votes_against", "skip": "votes_skip"}[vote]
    db.execute("UPDATE review_tasks SET " + col + "=" + col + "+1 WHERE task_id=?", (task_id,))
    task = db.execute("SELECT votes_for,votes_against,votes_skip,quorum,target_id,target_type "
                      "FROM review_tasks WHERE task_id=?", (task_id,)).fetchone()
    for_count, against, skip, quorum, target, target_type = task
    decision = ""
    threshold = 2 if target_type == "note" else (3 if target_type == "appeal" else 4)
    quorum_reached = for_count + against + skip >= quorum
    if quorum_reached and for_count >= threshold:
        decision = "approved"
    elif quorum_reached and against >= threshold:
        decision = "rejected"
    if decision:
        db.execute("UPDATE review_tasks SET status=?,decided_at=? WHERE task_id=?",
                   (decision, iso_now(), task_id))
        if target_type == "photo":
            if decision == "approved":
                approve_photo(db, target)
            else:
                db.execute("UPDATE cat_photos SET status='rejected',reviewed_at=? WHERE photo_id=?",
                           (iso_now(), target))
        elif target_type == "tag":
            photo_id, status = db.execute(
                "SELECT p.photo_id,p.status FROM cat_photo_tags t JOIN cat_photos p USING(photo_id) WHERE tag_id=?",
                (target,)).fetchone()
            if decision == "approved" and status != "approved":
                approve_photo(db, photo_id)
            db.execute("UPDATE cat_photo_tags SET status=? WHERE tag_id=?", (decision, target))
            if decision == "rejected" and status == "pending" and not db.execute(
                    "SELECT 1 FROM cat_photo_tags WHERE photo_id=? AND status='pending'", (photo_id,)).fetchone():
                db.execute("UPDATE cat_photos SET status='rejected',reviewed_at=? WHERE photo_id=?",
                           (iso_now(), photo_id))
        elif target_type == "note":
            db.execute("UPDATE cat_note_revisions SET status=?,reviewed_at=? WHERE revision_id=?",
                       (decision, iso_now(), target))
            if decision == "approved":
                row = db.execute("SELECT cat_id,text,device_hash FROM cat_note_revisions WHERE revision_id=?",
                                 (target,)).fetchone()
                if row:
                    db.execute("INSERT OR REPLACE INTO cat_notes(cat_id,text,updated_at,updated_by) "
                               "VALUES(?,?,?,?)", (row[0], row[1], iso_now(), row[2]))
        elif target_type == "appeal":
            db.execute("UPDATE appeals SET status=?,resolved_at=? WHERE appeal_id=?",
                       (decision, iso_now(), target))
            if decision == "approved":
                apply_appeal_changes(db, target)
    return {"decision": decision or "pending", "votes_for": for_count,
            "votes_against": against, "votes_skip": skip, "quorum": quorum,
            "kind": target_type}


rate_lock = threading.Lock()
rate_windows = {}


def client_is_kotlin(headers):
    package = (headers.get("X-NYNU-Package", "") or "").strip() if headers else ""
    return package == "cn.nynu.campus" or package.startswith("cn.nynu.campus.")


def update_manifest(kotlin=False):
    source = KOTLIN_RELEASE if kotlin else RELEASE
    if not source.is_file() or source.stat().st_size > 32768:
        return None
    manifest = json.loads(source.read_text(encoding="utf-8"))
    if not isinstance(manifest, dict):
        raise ValueError("update manifest")
    minimum = manifest.get("minVersionCode", 0)
    version = manifest.get("versionCode", 0)
    if type(minimum) is not int or type(version) is not int or not 0 <= minimum <= version:
        raise ValueError("minimum app version")
    if minimum and not (
        isinstance(manifest.get("versionName"), str)
        and matches(re.compile(r"[A-Za-z0-9.\-]{1,40}"), manifest["versionName"])
        and isinstance(manifest.get("notes"), str) and len(manifest["notes"]) <= 4000
        and isinstance(manifest.get("apk"), str)
        and matches(re.compile(r"/releases/[A-Za-z0-9._-]{1,100}\.apk"), manifest["apk"])
        and isinstance(manifest.get("sha256"), str)
        and matches(re.compile(r"[a-fA-F0-9]{64}"), manifest["sha256"])
    ):
        raise ValueError("update download")
    return manifest


def kotlin_update_manifest():
    return update_manifest(kotlin=True)


def gating_manifest(headers):
    """Version gates are per line: Kotlin has its own manifest; missing means no minimum."""
    if client_is_kotlin(headers):
        return kotlin_update_manifest() or {}
    return update_manifest() or {}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        # Do not persist IPs or request payloads in application logs.
        pass

    def reply(self, status, payload, mime="application/json; charset=utf-8", headers=(), csp=DEFAULT_CSP):
        body = (json.dumps(payload, ensure_ascii=False) if not isinstance(payload, str) else payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", csp)
        for key, value in headers:
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def error(self, status=400):
        self.reply(status, {"error": "请求暂时无法处理"})

    def limited(self, quota, scope=None):
        # The reverse proxy sets X-Real-IP and is the only process able to reach this listener.
        caller = self.headers.get("X-Real-IP", self.client_address[0])[:64]
        minute = int(time.monotonic()) // 60
        key = (caller, scope or urlsplit(self.path).path)
        with rate_lock:
            if len(rate_windows) > 4096:
                expired = [key for key, (window, _) in rate_windows.items() if window != minute]
                for old in expired:
                    del rate_windows[old]
                if len(rate_windows) > 4096:
                    return True
            window, count = rate_windows.get(key, (minute, 0))
            count = count + 1 if window == minute else 1
            rate_windows[key] = (minute, count)
            return count > quota

    def authorized(self):
        supplied = self.headers.get("Authorization", "")[:1024]
        expected = "Basic " + base64.b64encode(("admin:" + ADMIN).encode()).decode()
        if ADMIN and secrets.compare_digest(expected.encode(), supplied.encode()):
            return True
        self.reply(401, {"error": "请登录管理后台"}, headers=(("WWW-Authenticate", 'Basic realm="NYNU"'),))
        return False

    def app_version_allowed(self, route):
        if not route.startswith("/v1/") or route in ("/v1/update", "/v1/kotlin/update", "/v1/admin/import", "/v1/admin/preview"):
            return True
        manifest = gating_manifest(self.headers)
        minimum = manifest.get("minVersionCode", 0)
        supplied = self.headers.get("X-NYNU-Version", "")
        if not minimum or (re.fullmatch(r"[0-9]{1,10}", supplied) and int(supplied) >= minimum):
            return True
        self.reply(426, {"error": "upgrade_required", "minVersionCode": minimum})
        return False

    def do_GET(self):
        path = urlsplit(self.path)
        if path.path.startswith(mimi_native_api.PREFIX):
            return mimi_native_api.method_error(self, path.path)
        try:
            if path.path == "/v1/update":
                if self.limited(60): return self.error(429)
                manifest = update_manifest()
                return self.reply(200, manifest) if manifest is not None else self.error(404)
            if path.path == "/v1/kotlin/update":
                if self.limited(60): return self.error(429)
                manifest = kotlin_update_manifest()
                return self.reply(200, manifest) if manifest is not None else self.error(404)
            if path.path == "/v1/rules":
                if not self.app_version_allowed(path.path): return
                if self.limited(60): return self.error(429)
                term = parse_qs(path.query).get("term", [""])[0]
                if not matches(TERM, term): return self.error()
                with database() as db:
                    rows = db.execute("SELECT course, method FROM rules WHERE term = ? ORDER BY course", (term,)).fetchall()
                return self.reply(200, {"term":term, "rules": [{"course": course, "method": method} for course, method in rows]})
            if path.path in ("/admin", "/admin/feedback", "/admin/courses", "/admin/devices", "/admin/reviews", "/admin/appeals", "/admin/changes", "/admin/errors"):
                if self.limited(80): return self.error(429)
                if not self.authorized(): return
                query = parse_qs(path.query)
                with database() as db:
                    if path.path == "/admin/feedback":
                        page = feedback_page(db, query.get("category", [""])[0])
                    elif path.path == "/admin/courses":
                        page = courses_page(db)
                    elif path.path == "/admin/devices":
                        page = devices_page(db, query.get("message", [""])[0], query.get("q", [""])[0])
                    elif path.path == "/admin/reviews":
                        page = reviews_page(db, query.get("status", [""])[0] == "pending")
                    elif path.path == "/admin/changes":
                        page = changes_page(db)
                    elif path.path == "/admin/appeals":
                        page = appeals_page(db, query.get("status", [""])[0] == "pending")
                    elif path.path == "/admin/errors":
                        page = errors_page(db, query.get("kind", [""])[0])
                    else:
                        if "from" in query or "to" in query:
                            end = parse_day(query.get("to", [str(today())])[0])
                            start = parse_day(query.get("from", [str(end - timedelta(days=29))])[0])
                        else:
                            remembered = saved_admin_range(self.headers.get("Cookie", ""))
                            if remembered:
                                start, end = remembered
                            else:
                                end = today()
                                start = end - timedelta(days=29)
                        page = dashboard(db, start, end)
                        # The proxy strips the public prefix, but browsers match the public path.
                        cookie_path = _PUBLIC_ORIGIN.path.rstrip("/") + "/admin"
                        cookie = (f"nynu_admin_range={start}_{end}; Path={cookie_path}; "
                                  "Max-Age=31536000; HttpOnly; SameSite=Lax")
                        if _PUBLIC_ORIGIN.scheme == "https":
                            cookie += "; Secure"
                        return self.reply(200, page, "text/html; charset=utf-8",
                                          headers=(("Set-Cookie", cookie),))
                return self.reply(200, page, "text/html; charset=utf-8")
            self.error(404)
        except (ValueError, OSError, sqlite3.Error):
            self.error()

    def do_POST(self):
        route = urlsplit(self.path).path
        if route.startswith(mimi_native_api.PREFIX):
            return mimi_native_api.dispatch(self, route, sys.modules[__name__])
        try:
            if route not in ("/v1/stats", "/v1/feedback", "/v1/suggestions", "/admin/review", "/admin/device",
                             "/v1/device", "/v1/cats/photos", "/v1/cats/gallery", "/v1/cats/note",
                             "/v1/cats/catalog", "/v1/cats/updates", "/v1/cats/photo", "/v1/cats/preview", "/v1/cats/photo/delete", "/v1/cats/like", "/v1/appeals", "/v1/review/next", "/v1/review/vote", "/v1/cats/photo/tag", "/v1/admin/photo/identities", "/v1/admin/import", "/v1/admin/preview", "/v1/admin/cover", "/v1/cats/ranking", "/v1/cats/vote", "/v1/suggestions/cancel", "/v1/appeals/cancel", "/v1/error-report", "/v1/cats/submissions", "/v1/cats/photo/cancel", "/v1/admin/cat", "/v1/reviews/references", "/admin/appeals/cancel"):
                return self.error(404)
            if not self.app_version_allowed(route): return
            quota = {"/admin/review": 120, "/v1/suggestions": 24, "/v1/cats/photos": 12,
                     "/v1/cats/note": 30, "/v1/cats/catalog": 120, "/v1/cats/updates": 120,
                     "/v1/cats/photo": 240, "/v1/cats/preview": 240, "/v1/cats/gallery": 60,
                     "/v1/cats/photo/delete": 60, "/v1/cats/like": 120, "/v1/appeals": 24,
                     "/v1/review/vote": 120, "/v1/admin/import": 2000, "/v1/admin/preview": 2000,
                     "/v1/admin/cover": 240, "/v1/cats/ranking": 120, "/v1/cats/vote": 60,
                     "/v1/suggestions/cancel": 24, "/v1/appeals/cancel": 24,
                     "/v1/cats/submissions": 60, "/v1/cats/photo/cancel": 24,
                     "/v1/admin/cat": 60, "/v1/reviews/references": 60, "/v1/error-report": 20}.get(route, 40)
            if not RATE_LIMIT_DISABLED and self.limited(quota): return self.error(429)
            size = int(self.headers.get("Content-Length", "0"))
            max_size = 7 * 1024 * 1024 if route in ("/v1/cats/photos", "/v1/admin/import", "/v1/admin/preview", "/v1/admin/cover") else (32768 if route == "/v1/error-report" else (4 * 1024 * 1024 if route == "/v1/suggestions" else 24000))
            if not 0 < size <= max_size: return self.error(413)
            if route == "/admin/review":
                if not self.authorized(): return
                if self.headers.get("Origin") != os.environ["NYNU_ORIGIN"]: return self.error(403)
                form = parse_qs(self.rfile.read(size).decode())
                key = int(form["id"][0])
                decision = form["decision"][0]
                if decision not in ("approve", "reject"): return self.error()
                with database() as db:
                    # The write lock keeps concurrent review submissions from applying a stale decision.
                    db.execute("BEGIN IMMEDIATE")
                    row = db.execute("SELECT term,course,method,name FROM feedback WHERE id=?", (key,)).fetchone()
                    if row:
                        if decision == "approve":
                            db.execute("INSERT OR REPLACE INTO rules(term,course,method,name) VALUES(?,?,?,?)", row)
                        db.execute("DELETE FROM feedback WHERE id=?", (key,))
                destination = "courses" if form.get("next", [""])[0] == "courses" else "../admin"
                return self.reply(303, "", headers=(("Location", destination),))
            if route == "/admin/device":
                if not self.authorized(): return
                if self.headers.get("Origin") != os.environ["NYNU_ORIGIN"]: return self.error(403)
                form = parse_qs(self.rfile.read(size).decode())
                code = form.get("code", [""])[0]
                action = form.get("action", [""])[0]
                token = normalize_device_search(form.get("q", [""])[0][:24])
                destination = "../admin/devices" + (f"?q={token}" if token else "")
                try:
                    with database() as db:
                        change_device(db, code, action)
                except ValueError:
                    return self.reply(303, "", headers=(("Location", destination),))
                return self.reply(303, "", headers=(("Location", destination),))
            if route == "/admin/appeals/cancel":
                if not self.authorized(): return
                if self.headers.get("Origin") != os.environ["NYNU_ORIGIN"]: return self.error(403)
                form = parse_qs(self.rfile.read(size).decode())
                appeal_id = form.get("id", [""])[0]
                try:
                    with database() as db:
                        admin_cancel_appeal(db, appeal_id)
                except ValueError:
                    return self.reply(303, "", headers=(("Location", "../appeals"),))
                return self.reply(303, "", headers=(("Location", "../appeals"),))
            if self.headers.get_content_type() != "application/json": return self.error(415)
            data = json.loads(self.rfile.read(size))
            if route == "/v1/device":
                if not isinstance(data, dict): return self.error()
                client_package, client_channel = client_metadata(self.headers)
                with database() as db:
                    digest, code, role, status = register_device(
                        db, data.get("token"), data.get("code", ""), data.get("legacy_token", ""),
                        client_package=client_package, client_channel=client_channel)
                return self.reply(200, {"code": code, "role": role, "status": status})
            if route == "/v1/cats/photos":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = save_cat_photo(db, data.get("token"), data.get("cat_id", ""),
                                            data.get("cat_name", ""), data.get("image", ""),
                                            data.get("caption", ""), data.get("raw") is True,
                                            data.get("direct") is True, data.get("marks"),
                                            data.get("unknown_cats") is True)
                return self.reply(202, result)
            if route == "/v1/cats/submissions":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = my_submissions(db, data.get("token"))
                return self.reply(200, result)
            if route == "/v1/cats/photo/cancel":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cancel_submission(db, data.get("token"), data.get("photo_id", ""))
                return self.reply(200, result)
            if route == "/v1/admin/cat":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = admin_cat(db, data.get("token"), data.get("action", ""),
                                       data.get("cat_id", ""), data.get("name", ""),
                                       data.get("status", ""), data.get("note"))
                return self.reply(200, result)
            if route == "/v1/reviews/references":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = review_references(db, data.get("token"), data.get("task_id", ""),
                                               data.get("offset", 0))
                return self.reply(200, result)
            if route == "/v1/admin/import":
                if not self.authorized(): return
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = save_import_photo(db, data)
                return self.reply(201, result)
            if route == "/v1/admin/preview":
                if not self.authorized(): return
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = save_import_preview(db, data)
                return self.reply(201, result)
            if route == "/v1/admin/cover":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = save_cat_cover(db, data.get("token"), data.get("cat_id", ""), data.get("image", ""))
                return self.reply(200, result)
            if route == "/v1/cats/gallery":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cat_gallery(db, data.get("token"), data.get("cat_id", ""),
                                         data.get("before"), data.get("limit", 6), data.get("revision"))
                return self.reply(200, result)
            if route == "/v1/cats/catalog":
                if not isinstance(data, dict): return self.error()
                cover_ids = data.get("cover_ids")
                if cover_ids is not None:
                    if (not isinstance(cover_ids, list) or not 1 <= len(cover_ids) <= 24
                            or not all(isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9_-]{1,64}", value)
                                       for value in cover_ids)):
                        return self.error()
                    cover_ids = set(cover_ids)
                with database() as db:
                    result = cat_catalog(db, data.get("token"), cover_ids=cover_ids)
                return self.reply(200, result)
            if route == "/v1/cats/ranking":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cat_ranking(db, data.get("token"))
                return self.reply(200, result)
            if route == "/v1/cats/vote":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cat_vote(db, data.get("token"), data.get("cat_id", ""),
                                      data.get("cat_name", ""), data.get("votes", 1),
                                      data.get("cancel") is True)
                return self.reply(200, result)
            if route == "/v1/cats/updates":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cat_updates(db, data.get("token"), data.get("known", {}), data.get("version"))
                return self.reply(200, result)
            if route == "/v1/cats/photo":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cat_photo(db, data.get("token"), data.get("photo_id", ""))
                return self.reply(200, result)
            if route == "/v1/cats/preview":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cat_preview(db, data.get("token"), data.get("photo_id", ""))
                return self.reply(200, result)
            if route == "/v1/admin/photo/identities":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = manage_photo_identities(db, data.get("token"), data.get("photo_id"),
                                                     data.get("cat_ids"), data.get("unknown_cats") is True,
                                                     data.get("version"))
                return self.reply(200, result)
            if route == "/v1/cats/photo/tag":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = suggest_photo_tag(db, data.get("token"), data.get("photo_id"),
                                               data.get("cat_id"), data.get("mark", {}))
                return self.reply(202, result)
            if route == "/v1/cats/photo/delete":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = delete_cat_photo(db, data.get("token"), data.get("photo_id", ""), cat_id=data.get("cat_id"))
                return self.reply(200, result)
            if route == "/v1/cats/like":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = toggle_cat_like(db, data.get("token"), data.get("photo_id", ""))
                return self.reply(200, result)
            if route == "/v1/cats/note":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = save_note_revision(db, data.get("token"), data.get("cat_id", ""),
                                                data.get("cat_name", ""), data.get("text", ""))
                return self.reply(202, result)
            if route == "/v1/appeals":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = save_appeal(db, data.get("token"), data.get("target_type", ""),
                                         data.get("target_id", ""), data.get("reason_type", ""),
                                         data.get("detail", ""), data.get("contact", ""),
                                         data.get("suggest_name", ""), data.get("suggest_status", ""), data.get("cat_id"))
                return self.reply(202, result)
            if route == "/v1/appeals/cancel":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cancel_appeal(db, data.get("token"), data.get("ticket", ""))
                return self.reply(200, result)
            if route == "/v1/review/next":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = next_review(db, data.get("token"), data.get("kind"), data.get("viewed"))
                return self.reply(200, result)
            if route == "/v1/review/vote":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = vote_review(db, data.get("token"), data.get("task_id"), data.get("vote"))
                return self.reply(200, result)
            if route == "/v1/error-report":
                with database() as db:
                    result = save_error_report(db, data)
                return self.reply(200, result)
            if route == "/v1/stats":
                with database() as db:
                    result = stats(db, data, "kotlin" if client_is_kotlin(self.headers) else "")
                return self.reply(200, result)
            if route == "/v1/suggestions":
                with database() as db:
                    save_suggestion(db, data)
                return self.reply(202, {"accepted": True})
            if route == "/v1/suggestions/cancel":
                if not isinstance(data, dict): return self.error()
                with database() as db:
                    result = cancel_suggestion(db, data)
                return self.reply(200, result)
            with database() as db:
                if (not isinstance(data, dict) or not {"term", "course", "method"} <= data.keys()
                        or data.keys() - {"term", "course", "method", "name"}):
                    return self.error()
                term, course, method = data["term"], data["course"], data["method"]
                if not matches(TERM, term) or not matches(COURSE, course) or method not in ("考试", "考查"):
                    return self.error()
                name = data.get("name", "")
                if not isinstance(name, str) or len(name.strip()) > 80 or any(ord(ch) < 32 for ch in name):
                    return self.error()
                name = name.strip()
                db.execute(
                    "INSERT INTO feedback(term,course,method,name) VALUES (?,?,?,?) "
                    "ON CONFLICT(term,course,method) DO UPDATE SET "
                    "name=CASE WHEN excluded.name<>'' THEN excluded.name ELSE feedback.name END",
                    (term, course, method, name))
            self.reply(202, {"accepted": True})
        except sqlite3.OperationalError as error:
            if (getattr(error, "sqlite_errorcode", 0) & 255) in (sqlite3.SQLITE_BUSY, sqlite3.SQLITE_LOCKED):
                print("database busy", route, flush=True)
                return self.error(503)
            raise
        except (ValueError, KeyError, OSError, sqlite3.Error):
            self.error()


def main():
    if len(ADMIN) < 16 or not os.environ.get("NYNU_ORIGIN", "").startswith("https://"):
        raise SystemExit("设置至少 16 位 NYNU_ADMIN_PASSWORD 和 HTTPS NYNU_ORIGIN")
    from migrate import require_schema
    require_schema()
    with ThreadingHTTPServer(("127.0.0.1", int(os.environ.get("NYNU_PORT", "8781"))), Handler) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
