"""Versioned native Mimi contract; delegates business rules to campus_service."""
from dataclasses import dataclass
from datetime import datetime
import json
import os
import stat
import re
import sqlite3
import time

import mimi_identity_migration as identity

PREFIX = "/v2/mimi/"
JSON_LIMIT = 24_000
UPLOAD_LIMIT = 7 * 1024 * 1024
DEVICE = re.compile(r"[A-Za-z0-9_-]{16,128}")
CAT = re.compile(r"[A-Za-z0-9_-]{1,64}")
ID = re.compile(r"[a-f0-9]{32}")
TICKET = re.compile(r"[A-F0-9]{16}")
REVISION = re.compile(r"[0-9]{1,20}")
ITEM_REVISION = re.compile(r"[a-f0-9]{24}")
CURSOR = re.compile(r"[0-9T:+.Z-]{0,40}\|[a-f0-9]{32}")


@dataclass(frozen=True)
class Route:
    legacy: str
    quota: int
    function: str
    args: tuple = ()
    status: int = 200
    large: bool = False


ROUTES = {
    "device": Route("/v1/device", 40, "register_device",
                    (("code", ""), ("legacy_token", ""), ("identity_migration", None))),
    "catalog": Route("/v1/cats/catalog", 120, "@catalog", (("cover_ids", None),)),
    "updates": Route("/v1/cats/updates", 120, "cat_updates", (("known", {}), ("version", None))),
    "detail": Route("/v1/cats/catalog", 120, "@detail", ("cat_id",)),
    "gallery": Route("/v1/cats/gallery", 60, "@gallery", ("cat_id", ("before", None), ("limit", 6), ("revision", None))),
    "ranking": Route("/v1/cats/ranking", 120, "cat_ranking"),
    "vote": Route("/v1/cats/vote", 60, "cat_vote", ("cat_id", ("cat_name", ""), ("votes", 1), ("cancel", False))),
    "photo/original": Route("/v1/cats/photo", 240, "@original", ("photo_id",)),
    "photo/preview": Route("/v1/cats/preview", 240, "@preview", ("photo_id",)),
    "photo/like": Route("/v1/cats/like", 120, "set_cat_like", ("photo_id", "liked")),
    "photos": Route("/v1/cats/photos", 12, "save_cat_photo",
                    (("cat_id", ""), ("cat_name", ""), "image", ("caption", ""), ("raw", False),
                     ("direct", False), ("marks", None), ("unknown_cats", False)), 202, True),
    "submissions": Route("/v1/cats/submissions", 60, "my_submissions"),
    "photo/cancel": Route("/v1/cats/photo/cancel", 24, "cancel_submission", ("photo_id",)),
    "photo/tag": Route("/v1/cats/photo/tag", 40, "suggest_photo_tag", ("photo_id", "cat_id", ("mark", {})), 202),
    "note": Route("/v1/cats/note", 30, "save_note_revision", ("cat_id", ("cat_name", ""), "text"), 202),
    "appeals": Route("/v1/appeals", 24, "save_appeal",
                      ("target_type", "target_id", "reason_type", ("detail", ""), ("contact", ""),
                       ("suggest_name", ""), ("suggest_status", ""), ("cat_id", None)), 202),
    "appeals/cancel": Route("/v1/appeals/cancel", 24, "cancel_appeal", ("ticket",)),
    "review/next": Route("/v1/review/next", 40, "next_review", ("kind", ("viewed", None))),
    "review/references": Route("/v1/reviews/references", 60, "review_references", ("task_id", ("offset", 0))),
    "review/vote": Route("/v1/review/vote", 120, "vote_review", ("task_id", "vote")),
    "admin/cat": Route("/v1/admin/cat", 60, "admin_cat",
                       ("action", ("cat_id", ""), ("name", ""), ("status", ""), ("note", None))),
    "admin/photo/identities": Route("/v1/admin/photo/identities", 40, "manage_photo_identities",
                                    ("photo_id", ("cat_ids", None), ("unknown_cats", False), ("version", None))),
    "admin/photo/delete": Route("/v1/cats/photo/delete", 60, "@delete", ("photo_id", ("cat_id", None))),
    "admin/cover": Route("/v1/admin/cover", 240, "save_cat_cover", ("cat_id", "image"), large=True),
}


class ApiError(ValueError):
    def __init__(self, status, code, message):
        self.status, self.code, self.message = status, code, message


def error(handler, status, code, message, *, headers=(), **details):
    handler.reply(status, {"ok": False, "error": {"code": code, "message": message, **details}},
                  headers=headers)


def method_error(handler, path):
    if path[len(PREFIX):] in ROUTES:
        return error(handler, 405, "method_not_allowed", "仅支持 POST", headers=(("Allow", "POST"),))
    return error(handler, 404, "route_not_found", "接口不存在")


def check(value, condition, field):
    if not condition(value):
        invalid(field)


def invalid(field):
    raise ApiError(400, "invalid_request", f"参数无效：{field}")


def matches(pattern, value):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def mark(value, *, identity=False):
    if not isinstance(value, dict) or value.keys() - ({"x", "y", "cat_id"} if identity else {"x", "y"}):
        return False
    x, y = value.get("x"), value.get("y")
    return ((x is None and y is None) or all(type(n) in (int, float) and 0 <= n <= 1 for n in (x, y))) and (
        not identity or matches(CAT, value.get("cat_id")))


def validate(op, spec, data):
    if not isinstance(data, dict):
        invalid("body")
    token = data.get("token")
    if not matches(DEVICE, token):
        raise ApiError(401, "device_token_required", "需要有效的设备凭据")
    fields = dict(arg if isinstance(arg, tuple) else (arg, None) for arg in spec.args)
    if (data.keys() - fields.keys() - {"token"}
            or any(arg not in data for arg in spec.args if isinstance(arg, str))):
        invalid("body")
    for key, value in data.items():
        if key in {"cat_id", "target_id"}:
            empty_allowed = (key == "cat_id" and op in {"photos", "admin/cat"} and value == "")
            null_allowed = (key == "cat_id" and op in {"appeals", "admin/photo/delete"} and value is None)
            if not empty_allowed and not null_allowed:
                check(value, lambda x: matches(CAT, x), key)
        elif key in {"photo_id", "task_id", "ticket", "legacy_token", "before", "revision", "version"}:
            if key in {"before", "revision", "version"} and value is None:
                continue
            if key in {"revision", "version"} and value == "" and op != "admin/photo/identities":
                continue
            if key == "legacy_token" and value == "":
                continue
            pattern = {"before": CURSOR, "revision": REVISION, "ticket": TICKET, "legacy_token": DEVICE,
                       "version": ITEM_REVISION if op == "admin/photo/identities" else REVISION}.get(key, ID)
            check(value, lambda x: matches(pattern, x), key)
        elif key in {"raw", "direct", "unknown_cats", "cancel", "liked"}:
            check(value, lambda x: type(x) is bool, key)
        elif key in {"limit", "offset", "votes"}:
            lo, hi = {"limit": (1, 24), "offset": (0, 2**31 - 1), "votes": (1, 1)}[key]
            check(value, lambda x: type(x) is int and lo <= x <= hi, key)
        elif key in {"cover_ids", "cat_ids", "viewed"} and value is not None:
            pattern, lo, hi = {"cover_ids": (CAT, 1, 24), "cat_ids": (CAT, 1, 8), "viewed": (ID, 0, 100)}[key]
            check(value, lambda x: isinstance(x, list) and lo <= len(x) <= hi
                  and all(matches(pattern, i) for i in x) and len(set(x)) == len(x), key)
        elif key in {"mark", "marks"} and (value is not None or key == "mark"):
            if key == "mark":
                check(value, mark, key)
            else:
                check(value, lambda x: isinstance(x, list) and len(x) <= 8
                      and all(mark(i, identity=True) for i in x), key)
        elif key == "known":
            check(value, lambda x: isinstance(x, dict) and all(
                matches(CAT, cat) and isinstance(item, list) and len(item) == 2
                and (item[0] == "" or matches(ITEM_REVISION, item[0]))
                and type(item[1]) is int and 0 <= item[1] <= 2**31 - 1 for cat, item in x.items()
            ), key)
        elif key in {"cat_name", "name", "text", "note", "caption", "detail", "contact", "suggest_name", "code"}:
            if key == "note" and value is None:
                continue
            limit = {"cat_name": 60, "name": 60, "text": 1200, "note": 1200, "caption": 120,
                     "detail": 800, "contact": 120, "suggest_name": 60, "code": 7}[key]
            check(value, lambda x: isinstance(x, str) and len(x) <= limit, key)
            if key == "code" and value and not re.fullmatch(r"[A-Z2-9]{3}-[A-Z2-9]{3}", value):
                invalid(key)
        elif key in {"kind", "vote", "action", "target_type", "reason_type", "status", "suggest_status"}:
            states = ("", "campus", "adopted", "missing", "pending", "deceased")
            choices = {
                "kind": ("overview", "photo", "note", "appeal"), "vote": ("yes", "no", "skip"),
                "action": ("create", "update"), "target_type": ("cat", "photo", "note"),
                "reason_type": ("name", "photo", "status", "duplicate", "copyright", "other"),
                "status": states, "suggest_status": states,
            }
            check(value, lambda x: isinstance(x, str) and x in choices[key], key)
        elif key == "image":
            check(value, lambda x: isinstance(x, str)
                  and re.match(r"^data:image/[a-zA-Z0-9.+-]+;base64,", x) is not None, key)
    if op == "device":
        legacy = data.get("legacy_token", "")
        if legacy:
            if legacy == token or data.get("identity_migration") != identity.PROTOCOL:
                invalid("identity_migration")
        elif "identity_migration" in data:
            invalid("legacy_token")
    if op == "gallery" and data.get("before") is not None and not matches(REVISION, data.get("revision")):
        invalid("revision")
    if op == "admin/cat":
        if data["action"] == "update" and not data.get("cat_id"):
            invalid("cat_id")
        if data["action"] == "create" and not data.get("name", "").strip():
            invalid("name")
    if op == "admin/photo/identities" and data.get("cat_ids") is not None and not matches(
            ITEM_REVISION, data.get("version")):
        invalid("version")
    return [token, *(data.get(key, default) for key, default in fields.items())]


def result_for(service, db, op, spec, args, client_package="", client_channel=""):
    token = args[0]
    if spec.function == "@catalog":
        return service.cat_catalog(db, token, cover_ids=set(args[1]) if args[1] else None)
    if spec.function == "@detail":
        catalog = service.cat_catalog(db, token, cover_ids={args[1]})
        if not catalog["cats"]:
            raise ApiError(404, "resource_not_found", "未找到猫咪档案")
        return {"version": catalog["version"], "cat": catalog["cats"][0]}
    if spec.function == "@gallery":
        gallery = service.cat_gallery(db, *args, require_cat=True)
        gallery["reset"] = args[2] is not None and not gallery["append"]
        return gallery
    if spec.function == "@delete":
        return service.delete_cat_photo(db, token, args[1], cat_id=args[2])
    if spec.function in {"@original", "@preview"}:
        return service.read_cat_media(db, token, args[1], preview=spec.function == "@preview")
    if op == "device":
        code, legacy, _protocol = args[1:]
        if legacy:
            try:
                row = identity.transfer(db, service.device_hash(legacy), service.device_hash(token),
                                        code, service.iso_now(), int(time.time()))
            except identity.MigrationDenied as exc:
                raise ApiError(*exc.args) from None
            code, role, status = row
            if client_package or client_channel:
                db.execute("UPDATE devices SET client_package=CASE WHEN ?<>'' THEN ? ELSE client_package END, "
                           "client_channel=CASE WHEN ?<>'' THEN ? ELSE client_channel END WHERE device_hash=?",
                           (client_package, client_package, client_channel, client_channel, service.device_hash(token)))
            return {"code": code, "role": role, "status": status, "identity_migrated": True}
        _digest, code, role, status = service.register_device(
            db, token, code, client_package=client_package, client_channel=client_channel)
        return {"code": code, "role": role, "status": status}
    if op == "photos":
        try:
            return service.save_cat_photo(db, *args, strict_direct=True)
        except service.StrictDirectForbidden:
            raise ApiError(403, "forbidden", "需要有效管理员身份") from None
    return getattr(service, spec.function)(db, *args)


def public_values(value, zone):
    """Only normalize the timestamp fields in the existing allowlisted API results."""
    if isinstance(value, list):
        return [public_values(item, zone) for item in value]
    if isinstance(value, dict):
        return {k: normalized_date(v, zone) if k in {"created_at", "reviewed_at", "updated_at"}
                else public_values(v, zone) for k, v in value.items()}
    return value


def normalized_date(raw, zone):
    if not isinstance(raw, str) or not raw:
        return None
    try:
        stamp = datetime.fromisoformat(raw)
        return (stamp if stamp.tzinfo else stamp.replace(tzinfo=zone)).isoformat()
    except ValueError:
        return None


class PrivateMedia:
    def __init__(self, path):
        self.file = path.open("rb")
        try:
            meta = os.fstat(self.file.fileno())
            if not stat.S_ISREG(meta.st_mode) or not 0 < meta.st_size <= 8 * 1024 * 1024:
                raise ValueError("photo")
            self.size = meta.st_size
            head = self.file.read(12)
            self.file.seek(0)
            self.mime = ("image/jpeg" if head.startswith(bytes.fromhex("ffd8ff")) else
                         "image/png" if head.startswith(bytes.fromhex("89504e470d0a1a0a")) else
                         "image/webp" if head[:4] == b"RIFF" and head[8:12] == b"WEBP" else
                         "image/gif" if head.startswith((b"GIF87a", b"GIF89a")) else "application/octet-stream")
        except BaseException:
            self.close()
            raise

    def __iter__(self):
        remaining = self.size
        try:
            while remaining:
                block = self.file.read(min(64 * 1024, remaining))
                if not block:
                    raise OSError("private media length changed")
                remaining -= len(block)
                yield block
        finally:
            self.close()

    def close(self):
        self.file.close()


def asset_reply(handler, media):
    # The WSGI server owns/ closes the iterable even when a client disconnects.
    handler.send_response(200)
    handler.send_header("Content-Type", media.mime)
    handler.send_header("Content-Length", str(media.size))
    handler.send_header("Cache-Control", "private, no-store")
    handler.send_header("X-Content-Type-Options", "nosniff")
    handler.send_header("Content-Security-Policy", "default-src 'none'")
    handler.end_headers()
    if hasattr(handler.wfile, "set_private_media"):
        handler.wfile.set_private_media(media)
    else:
        for block in media:
            handler.wfile.write(block)



def pairs(items):
    value = dict(items)
    if len(value) != len(items):
        invalid("body")
    return value


def reject_constant(_):
    invalid("body")


def dispatch(handler, path, service):
    op = path[len(PREFIX):]
    spec = ROUTES.get(op)
    if spec is None:
        return error(handler, 404, "route_not_found", "接口不存在")
    media = None
    try:
        try:
            manifest = service.gating_manifest(handler.headers)
        except (ValueError, OSError, RecursionError):
            # Configuration is server-owned; a different request cannot repair it.
            return error(handler, 503, "temporarily_unavailable", "服务配置暂不可用")
        minimum = manifest.get("minVersionCode", 0)
        version = handler.headers.get("X-NYNU-Version", "")
        if minimum and (not re.fullmatch(r"[0-9]{1,10}", version) or int(version) < minimum):
            return error(handler, 426, "upgrade_required", "需要更新客户端", minVersionCode=minimum)
        if not service.RATE_LIMIT_DISABLED and handler.limited(spec.quota, scope=spec.legacy):
            return error(handler, 429, "rate_limited", "请求过于频繁，请稍后再试")
        if handler.headers.get_content_type() != "application/json":
            return error(handler, 415, "unsupported_media_type", "需要 application/json")
        length = handler.headers.get("Content-Length", "")
        if not re.fullmatch(r"[0-9]{1,10}", length) or int(length) == 0:
            return error(handler, 400, "invalid_request", "需要有效的 JSON 请求体")
        size = int(length)
        if size > (UPLOAD_LIMIT if spec.large else JSON_LIMIT):
            return error(handler, 413, "payload_too_large", "请求体超过大小上限")
        data = json.loads(handler.rfile.read(size).decode("utf-8"), object_pairs_hook=pairs,
                          parse_constant=reject_constant)
        args = validate(op, spec, data)
        client_package, client_channel = service.client_metadata(handler.headers)
        with service.database() as db:
            result = result_for(service, db, op, spec, args, client_package, client_channel)
            if isinstance(result, PrivateMedia):
                media = result
        if media is not None:
            asset_reply(handler, media)
            media = None
            return
        if result.get("conflict") is True:
            return error(handler, 409, "revision_conflict", "数据已更新，请重新读取")
        return handler.reply(spec.status, {"ok": True, "data": public_values(result, service.BEIJING)})
    except ApiError as exc:
        return error(handler, exc.status, exc.code, exc.message)
    except sqlite3.OperationalError as exc:
        if getattr(exc, "sqlite_errorcode", 0) & 255 in (sqlite3.SQLITE_BUSY, sqlite3.SQLITE_LOCKED):
            return error(handler, 503, "temporarily_unavailable", "数据库繁忙，请稍后再试")
        return error(handler, 500, "internal_error", "请求暂时无法处理")
    except (sqlite3.Error, OSError):
        return error(handler, 500, "internal_error", "请求暂时无法处理")
    except (ValueError, RecursionError) as exc:
        reason = str(exc)
        if reason in {"device blocked", "admin", "admin required", "own review"}:
            return error(handler, 403, "forbidden", "没有权限执行此操作")
        if (reason in {"not owner", "not found", "photo association"}
                or reason == "photo" and op in {"photo/original", "photo/preview", "photo/like",
                                                "photo/tag", "admin/photo/identities", "admin/photo/delete"}
                or reason == "task" and op == "review/references"):
            return error(handler, 404, "resource_not_found", "未找到请求的资源")
        if reason in {"already voted", "votes used", "task closed", "already identified",
                      "not pending", "processed", "too many identities"}:
            code = "vote_limit" if reason == "votes used" else "state_conflict"
            return error(handler, 409, code, "此操作与当前状态冲突")
        return error(handler, 400, "invalid_request", "请求参数或目标无效")
    finally:
        if media is not None:
            media.close()
