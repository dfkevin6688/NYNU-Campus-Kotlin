#!/usr/bin/env python3
"""Public repository checks for the Android client and Go backend.

The public tree may contain the main Android app, its shared modules, synthetic
sample maps, reviewed Go production sources/assets/tests, curated docs and
hardened examples. Real maps, legacy Python server, private data, credentials,
internal reports and build artifacts are refused.

Usage: python3 scripts/verify_public.py [--apk <built-debug-apk>]
"""
import argparse
import hashlib
import io
import json
import os
import re
import struct
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FAILURES = []

TEXT_SUFFIXES = (".kt", ".java", ".js", ".css", ".html", ".xml", ".gradle", ".json", ".md", ".py",
                 ".yml", ".yaml", ".txt", ".properties", ".pro", ".go", ".mod", ".sum", ".sh",
                 ".sql", ".example", ".gitignore", ".gitattributes")

# Explicit allowlist for server-go. This is intentionally an exact file list, not
# a directory copier: legacy migration/rollback code, internal reports, perf
# tools, production deployment files and binaries are not part of the public set.
SERVER_GO_ALLOWED = frozenset({
    "server-go/README.md",
    "server-go/THIRD_PARTY_NOTICES.md",
    "server-go/cmd/backup/main.go",
    "server-go/cmd/campus/main.go",
    "server-go/cmd/migrate/main.go",
    "server-go/cmd/seed/main.go",
    "server-go/deploy/backup.sh",
    "server-go/deploy/build-linux.sh",
    "server-go/deploy/healthcheck.sh",
    "server-go/deploy/nynu-campus-go.env.example",
    "server-go/deploy/restore.sh",
    "server-go/deploy/verify-backup.sh",
    "server-go/go.mod",
    "server-go/go.sum",
    "server-go/internal/admin/admin.go",
    "server-go/internal/admin/dashboard.go",
    "server-go/internal/admin/manage.go",
    "server-go/internal/admin/manage_devices.go",
    "server-go/internal/admin/manage_map.go",
    "server-go/internal/admin/manage_ops.go",
    "server-go/internal/admin/manage_photos.go",
    "server-go/internal/admin/monitor.go",
    "server-go/internal/admin/pages.go",
    "server-go/internal/admin/pages_audit.go",
    "server-go/internal/admin/pages_courses.go",
    "server-go/internal/admin/pages_reviews.go",
    "server-go/internal/admin/util.go",
    "server-go/internal/apierr/apierr.go",
    "server-go/internal/apputil/apputil.go",
    "server-go/internal/apputil/pyjson.go",
    "server-go/internal/auth/auth.go",
    "server-go/internal/backup/backup.go",
    "server-go/internal/backup/prune.go",
    "server-go/internal/backup/prune_test.go",
    "server-go/internal/campusmap/base.go",
    "server-go/internal/campusmap/hd.go",
    "server-go/internal/campusmap/identity.go",
    "server-go/internal/coursereview/review.go",
    "server-go/internal/cats/admin_ops.go",
    "server-go/internal/cats/catalog.go",
    "server-go/internal/cats/cleanup.go",
    "server-go/internal/cats/gallery.go",
    "server-go/internal/cats/helpers.go",
    "server-go/internal/cats/notes_appeals.go",
    "server-go/internal/cats/photos.go",
    "server-go/internal/cats/photos_import.go",
    "server-go/internal/cats/photos_manage.go",
    "server-go/internal/cats/review.go",
    "server-go/internal/cats/service.go",
    "server-go/internal/cats/sightings.go",
    "server-go/internal/catsseed/seed.go",
    "server-go/internal/config/config.go",
    "server-go/internal/config/config_test.go",
    "server-go/internal/database/database.go",
    "server-go/internal/database/stats.go",
    "server-go/internal/feedback/feedback.go",
    "server-go/internal/httpapi/admin_accounts.go",
    "server-go/internal/httpapi/admin_cat_profiles.go",
    "server-go/internal/httpapi/admin_session.go",
    "server-go/internal/httpapi/adminapi.go",
    "server-go/internal/httpapi/adminapi_apk.go",
    "server-go/internal/httpapi/adminapi_apk_test.go",
    "server-go/internal/httpapi/adminapi_basic.go",
    "server-go/internal/httpapi/adminapi_cats.go",
    "server-go/internal/httpapi/adminapi_courses.go",
    "server-go/internal/httpapi/adminapi_cover.go",
    "server-go/internal/httpapi/adminapi_disk_unix.go",
    "server-go/internal/httpapi/adminapi_disk_windows.go",
    "server-go/internal/httpapi/adminapi_dispatch.go",
    "server-go/internal/httpapi/adminapi_export.go",
    "server-go/internal/httpapi/adminapi_feedback.go",
    "server-go/internal/httpapi/adminapi_helper.go",
    "server-go/internal/httpapi/adminapi_map.go",
    "server-go/internal/httpapi/adminapi_misc.go",
    "server-go/internal/httpapi/adminapi_ops.go",
    "server-go/internal/httpapi/adminapi_ota.go",
    "server-go/internal/httpapi/adminapi_photo.go",
    "server-go/internal/httpapi/adminapi_quiz.go",
    "server-go/internal/httpapi/adminapi_quiz_test.go",
    "server-go/internal/httpapi/adminapi_read.go",
    "server-go/internal/httpapi/admin_routes.go",
    "server-go/internal/httpapi/adminapi_reviews.go",
    "server-go/internal/httpapi/adminapi_update.go",
    "server-go/internal/httpapi/adminapi_upload.go",
    "server-go/internal/httpapi/adminapi_write.go",
    "server-go/internal/httpapi/adminapi_write_cats.go",
    "server-go/internal/httpapi/adminapi_write_misc.go",
    "server-go/internal/httpapi/adminapi_write_photos.go",
    "server-go/internal/httpapi/cat_sightings.go",
    "server-go/internal/httpapi/hd.go",
    "server-go/internal/httpapi/helpers.go",
    "server-go/internal/httpapi/jsonutil.go",
    "server-go/internal/httpapi/middleware.go",
    "server-go/internal/httpapi/mimi.go",
    "server-go/internal/httpapi/mimi_dispatch.go",
    "server-go/internal/httpapi/mimi_private_media.go",
    "server-go/internal/httpapi/mimi_response.go",
    "server-go/internal/httpapi/mimi_routes.go",
    "server-go/internal/httpapi/mimi_validation.go",
    "server-go/internal/httpapi/monitor.go",
    "server-go/internal/httpapi/ratelimit.go",
    "server-go/internal/httpapi/respond.go",
    "server-go/internal/httpapi/server.go",
    "server-go/internal/httpapi/upload_gate_test.go",
    "server-go/internal/httpapi/v1.go",
    "server-go/internal/httpapi/v1_admin.go",
    "server-go/internal/httpapi/v1_cats.go",
    "server-go/internal/httpapi/v1_feedback.go",
    "server-go/internal/httpapi/v1_get.go",
    "server-go/internal/httpapi/v1_helpers.go",
    "server-go/internal/httpapi/v1_photos.go",
    "server-go/internal/httpapi/v1_review.go",
    "server-go/internal/media/exif.go",
    "server-go/internal/media/media.go",
    "server-go/internal/media/media_test.go",
    "server-go/internal/media/queue_test.go",
    "server-go/internal/media/sanitize.go",
    "server-go/internal/media/webp_backend.go",
    "server-go/internal/media/webp_backend_dynamic.go",
    "server-go/internal/media/webp_backend_nodynamic.go",
    "server-go/internal/media/webp_backend_test.go",
    "server-go/internal/monitor/monitor.go",
    "server-go/internal/monitor/monitor_test.go",
    "server-go/internal/offsite/oss.go",
    "server-go/internal/pathsafe/pathsafe.go",
    "server-go/internal/statistics/statistics.go",
    "server-go/internal/update/update.go",
    "server-go/migrations/0001_init.sql",
    "server-go/migrations/0002_seed_aliases.sql",
    "server-go/migrations/0003_admin_accounts.sql",
    "server-go/migrations/0004_cat_sightings.sql",
    "server-go/migrations/embed.go",
    "server-go/migrations/rollback/0004_cat_sightings_down.sql",
    "server-go/migrations/0005_suggestion_workflow.sql",
    "server-go/migrations/rollback/0005_suggestion_workflow_down.sql",
    "server-go/tests/admin_appeals_test.go",
    "server-go/tests/adminapi_test.go",
    "server-go/tests/adminapi_quiz_test.go",
    "server-go/tests/adminapi_error_layers_test.go",
    "server-go/migrations/0006_suggestion_device_index.sql",
    "server-go/migrations/rollback/0006_suggestion_device_index_down.sql",
    "server-go/migrations/0007_gallery_member_indexes.sql",
    "server-go/migrations/rollback/0007_gallery_member_indexes_down.sql",
    "server-go/tests/feedback_state_index_test.go",
    "server-go/tests/admin_feedback_export_test.go",
    "server-go/internal/hot/config.go",
    "server-go/internal/hot/hot_test.go",
    "server-go/cmd/quizpublish/main.go",
    "server-go/internal/quiz/document.go",
    "server-go/internal/quiz/layout.go",
    "server-go/internal/quiz/model.go",
    "server-go/internal/quiz/release.go",
    "server-go/internal/quiz/store.go",
    "server-go/internal/quiz/validate.go",
    "server-go/internal/httpapi/quiz.go",
    "server-go/cmd/quizpublish/main_test.go",
    "server-go/internal/quiz/fixture_test.go",
    "server-go/internal/quiz/release_test.go",
    "server-go/internal/quiz/store_test.go",
    "server-go/internal/quiz/validate_test.go",
    "server-go/internal/httpapi/quiz_test.go",
    "server-go/internal/hot/service.go",
    "server-go/internal/hot/types.go",
    "server-go/internal/zanao/web.go",
    "server-go/internal/zanao/web_test.go",
    "server-go/internal/httpapi/hot.go",
    "server-go/internal/httpapi/adminapi_hot.go",
    "server-go/migrations/0008_hot.sql",
    "server-go/tests/android_contract_test.go",
    "server-go/tests/backup_test.go",
    "server-go/tests/base_map_test.go",
    "server-go/tests/cat_sightings_test.go",
    "server-go/tests/concurrency_test.go",
    "server-go/tests/core_test.go",
    "server-go/tests/env_test.go",
    "server-go/tests/feedback_workflow_test.go",
    "server-go/tests/hd_test.go",
    "server-go/tests/robustness_test.go",
    "server-go/tests/v1_test.go",
    "server-go/web/embed.go",
    "server-go/web/static/admin/admin.css",
    "server-go/web/static/admin/admin.js",
    "server-go/web/static/admin/cats-admin.js",
    "server-go/web/templates/admin/layout.html",
})

GO_MODULES = (
    "github.com/gen2brain/webp", "github.com/go-chi/chi/v5", "golang.org/x/image",
    "modernc.org/sqlite", "github.com/dustin/go-humanize", "github.com/ebitengine/purego",
    "github.com/google/uuid", "github.com/mattn/go-isatty", "github.com/ncruces/go-strftime",
    "github.com/remyoudompheng/bigfft", "golang.org/x/sys", "modernc.org/libc",
    "modernc.org/mathutil", "modernc.org/memory",
)


def check(label, condition, detail=""):
    if condition:
        print("PASS  " + label)
    else:
        FAILURES.append(label)
        print("FAIL  %s %s" % (label, detail))


def rel_files(base):
    out = []
    full = os.path.join(ROOT, base)
    if not os.path.isdir(full):
        return out
    for dp, dn, fs in os.walk(full):
        dn[:] = [d for d in dn if d not in ("build", ".gradle", ".kotlin", ".idea", "__pycache__", ".git")]
        for f in fs:
            out.append(os.path.relpath(os.path.join(dp, f), ROOT).replace(os.sep, "/"))
    return sorted(out)


def read(rel):
    with io.open(os.path.join(ROOT, *rel.split("/")), encoding="utf-8") as fh:
        return fh.read()


def exists(rel):
    return os.path.exists(os.path.join(ROOT, *rel.split("/")))


def verify_sample_map():
    base = "app/src/main/assets/campus-map-sample/campus-map"
    manifest_path = base + "/manifest.json"
    if not os.path.isfile(os.path.join(ROOT, manifest_path)):
        check("synthetic sample map manifest exists", False)
        return
    try:
        manifest = json.loads(read(manifest_path))
    except Exception as exc:  # noqa: BLE001
        check("synthetic sample map manifest parses", False, str(exc))
        return
    files = manifest.get("files")
    checksums = manifest.get("checksums")
    manifest_dir = os.path.dirname(os.path.join(ROOT, manifest_path))
    actual = sorted(os.listdir(manifest_dir))
    expected = sorted(["manifest.json"] + list(files.keys() if isinstance(files, dict) else []))
    ok = (manifest.get("demo") is True
          and isinstance(files, dict) and set(files) == {"outdoor.json", "indoor-9001.json", "indoor-9002.json", "indoor-9003.json"}
          and isinstance(checksums, dict) and set(checksums) == set(files)
          and actual == expected)
    if ok:
        for name, digest in checksums.items():
            data = open(os.path.join(manifest_dir, name), "rb").read()
            if hashlib.sha256(data).hexdigest() != digest:
                ok = False
                break
    ids = sorted({int(b.get("id", -1)) for b in manifest.get("buildings", [])})
    check("synthetic sample map strict (demo=true, buildings 9001-9003, files+checksums only)",
          ok and ids == [9001, 9002, 9003], "actual=%s ids=%s" % (actual, ids))


def verify_apk(path):
    if not os.path.isfile(path):
        check("APK exists", False, path)
        return
    with zipfile.ZipFile(path) as zf:
        names = set(zf.namelist())
        assets = sorted(n for n in names if n.startswith("assets/"))
        sample_ok = any(n.startswith("assets/campus-map-sample/campus-map/") for n in assets)
        real_map = [n for n in assets if n.startswith("assets/campus-map/")]
        collector = [n for n in assets if "collector" in n.lower()]
        dex = b"".join(zf.read(n) for n in names if n.startswith("classes") and n.endswith(".dex"))
        markers = [b"HdDebugFixtureTransport", b"HdDebugTestHooks", b"HdDebugHooksInitProvider",
                   b"hd_test_identity", b"z20-fixture01", b"NativePreviewActivity"]
        present = [m.decode() for m in markers if m in dex]
        check("APK contains synthetic sample map assets", sample_ok)
        check("APK contains no real map / collector assets", not real_map and not collector,
              str((real_map[:2], collector[:2])))
        check("APK contains no Debug-only fixture / preview / test identity implementation", not present, str(present))


def check_screenshot(path):
    raw = open(os.path.join(ROOT, *path.split("/")), "rb").read()
    if raw[:8] != b"\x89PNG\r\n\x1a\n" or len(raw) < 24:
        return None
    return struct.unpack(">II", raw[16:24])


def verify_server_go(tree_files, ci):
    actual = {f for f in tree_files if f.startswith("server-go/")}
    extra = sorted(actual - SERVER_GO_ALLOWED)
    missing = sorted(SERVER_GO_ALLOWED - actual)
    check("server-go public file allowlist is exact (no private/extra files)", not extra and not missing,
          "extra=%s missing=%s" % (extra[:5], missing[:5]))
    go_prod = sorted(p for p in actual
                     if p.startswith("server-go/") and p.endswith(".go") and not p.endswith("_test.go"))
    go_packages = {p.rsplit("/", 1)[0] for p in go_prod}
    missing_edges = []
    for p in go_prod:
        for dependency in re.findall(r'"nynu-campus/server-go/(internal/[\w/.-]+)"', read(p)):
            if "server-go/" + dependency not in go_packages:
                missing_edges.append(p.rsplit("/", 1)[-1] + " requires " + dependency)
    check("Go public packages have complete internal dependencies", not missing_edges,
          "; ".join(missing_edges[:8]))
    check("Go production entrypoints, migrations, admin assets and server README exist",
          all(exists(p) for p in ("server-go/cmd/campus/main.go", "server-go/cmd/migrate/main.go",
                                  "server-go/cmd/backup/main.go", "server-go/migrations/0001_init.sql",
                                  "server-go/migrations/embed.go", "server-go/web/embed.go",
                                  "server-go/web/templates/admin/layout.html", "server-go/web/static/admin/admin.js",
                                  "server-go/web/static/admin/admin.css", "server-go/README.md")))
    gomod = read("server-go/go.mod")
    check("Go module is nynu-campus/server-go on Go 1.26.3 with audited direct dependencies",
          "module nynu-campus/server-go" in gomod and re.search(r"^go 1\.26\.3\s*$", gomod, re.M) is not None
          and all(m in gomod for m in ("github.com/gen2brain/webp v0.6.4", "github.com/go-chi/chi/v5 v5.5.0",
                                       "golang.org/x/image v0.49.0", "modernc.org/sqlite v1.64.0")))
    notices = read("server-go/THIRD_PARTY_NOTICES.md")
    check("third-party notices cover every module declared in go.mod",
          all(m in notices for m in GO_MODULES) and "GNU GPL v3.0" in notices)
    sql = read("server-go/migrations/0001_init.sql")
    check("Go database initialization migration is schema-only embedded SQL",
          "CREATE TABLE catalog_state" in sql and "CREATE TABLE devices" in sql
          and "go:embed *.sql" in read("server-go/migrations/embed.go"))
    web_js = read("server-go/web/static/admin/admin.js")
    bootstrap = read("server-go/internal/httpapi/server.go")
    check("Go admin UI is embedded and protected by Basic auth",
          "go:embed templates/admin/*.html static/admin/*" in read("server-go/web/embed.go")
          and "requireAdmin" in bootstrap and "AdminHeader" in read("server-go/internal/auth/auth.go"))
    env_example = read("server-go/deploy/nynu-campus-go.env.example")
    admin_lines = [line.strip() for line in env_example.splitlines() if re.match(r"^NYNU_ADMIN_PASSWORD\s*=", line.strip())]
    check("example environment has no default usable admin password",
          admin_lines == ["NYNU_ADMIN_PASSWORD="] and "NYNU_HD_ENABLED=0" in env_example
          and "NYNU_ENV=development" in env_example)
    backup_go = read("server-go/internal/backup/backup.go")
    check("backup/restore cleanup is confined to uniquely created staging directories",
          all(s in backup_go for s in ('finalDir := filepath.Join(opts.OutDir, "backup-"+stamp)',
                                       'partial := finalDir + ".partial"', "success := false",
                                       "if !success {", "removeTree(partial)")))
    scripts = sorted(p for p in actual if p.endswith(".sh"))
    bad_scripts = []
    for rel in scripts:
        text = read(rel)
        if ("set -euo pipefail" not in text or re.search(r"(?m)^\s*rm\s+-[A-Za-z]*[rf]", text)
                or re.search(r"(?i)rmtree|remove-item|shutil\.rmtree", text)
                or any(word in text for word in ("sudo ", "systemctl ", "/etc/systemd/", "userdel "))):
            bad_scripts.append(rel)
    check("all public server scripts use strict mode and contain no recursive/root cleanup",
          scripts == sorted(p for p in SERVER_GO_ALLOWED if p.endswith(".sh")) and not bad_scripts, str(bad_scripts))
    go_markers = ("WorkBuddy", "896MiB", "Alibaba Cloud Linux", "G18", "G19", "G23", "legacy_schema.json",
                  "/var/lib/nynu-campus", "legacy-migrate", "rollback-export", "docs/artifacts")
    marker_hits = []
    for rel in sorted(actual):
        if not rel.endswith(TEXT_SUFFIXES):
            continue
        text = read(rel)
        marker_hits.extend(rel + ":" + marker for marker in go_markers if marker in text)
    check("server-go contains no internal reports, host sizing, legacy tools or private paths",
          not marker_hits, str(marker_hits[:4]))
    check("Go CI job runs gofmt, go vet, go test and Linux pure-Go build with synthetic data",
          all(s in ci for s in ("  go:\n", "actions/setup-go@v7", "go-version-file: server-go/go.mod",
                                 "gofmt -l .", "go vet -tags nodynamic ./...",
                                 "go test -count=1 -tags nodynamic ./...", "bash deploy/build-linux.sh ci",
                                 "sha256sum -c SHA256SUMS")) and "CGO_ENABLED: '0'" in ci)
    readme = read("server-go/README.md")
    check("Go README documents required setup, admin init, WebP, client origin, HTTPS and backup/restore",
          all(s in readme for s in ("Go 1.26.3", "SQLite", "WebP", "NYNU_ADMIN_PASSWORD",
                                    "-PnynuServiceOrigin=https://campus.example.edu/nynu",
                                    "nginx", "cmd/backup backup", "cmd/backup verify", "cmd/backup restore",
                                    "管理员没有默认密码", "不提供默认管理员密码")))
    return web_js


def verify_architecture(ci):
    required = ("scripts/check_architecture.init.gradle", "scripts/check_kotlin_boundaries.py",
                "scripts/check_module_deps.py", "scripts/kotlin_boundaries.json",
                "scripts/architecture_policy.json")
    missing = [rel for rel in required if not exists(rel)]
    check("public architecture files present", not missing, str(missing))
    if missing:
        return

    from check_module_deps import LOCAL_ONLY, load_policy, modules

    policy, error = load_policy(ROOT)
    check("public architecture policy matches settings and contains only public modules",
          not error and policy["profile"] == "public"
          and LOCAL_ONLY not in policy["modules"]
          and set(policy["modules"]) == modules(ROOT)
          and all(spec["visibility"] == "public" for spec in policy["modules"].values()),
          error or "")
    arch_step = ci.find("- name: Check Android architecture")
    build_step = ci.find("- name: Test and build Android")
    command = ("--no-configuration-cache --no-configure-on-demand --console=plain "
               "-I scripts/check_architecture.init.gradle :checkArchitecture")
    check("public CI runs and archives the architecture gate before Android build",
          0 <= arch_step < build_step and command in ci[arch_step:build_step]
          and "build/reports/architecture/check.txt" in ci
          and "$" + "{{ runner.temp }}/architecture.log" in ci)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", help="Optional built sample Debug APK to inspect")
    args = ap.parse_args()

    # Layout, public modules and the Android/Gradle build.
    required_dirs = ("app", "core/designsystem", "core/qr/src/main/kotlin", "core/qr/src/test/kotlin",
                     "core/qr/src/main/res/layout", "map-core", "native-shared", "gradle/wrapper",
                     "feature/catalogue/src/main/kotlin", "feature/catalogue/src/test/kotlin",
                     "feature/library/src/main/kotlin", "feature/library/src/test/kotlin",
                     "feature/feedback/src/main/kotlin", "feature/feedback/src/test/kotlin",
                     "feature/timetable/src/main/kotlin", "feature/timetable/src/test/kotlin",
                     "feature/academic/src/main/kotlin", "feature/academic/src/test/kotlin",
                     "feature/learning/src/main/kotlin", "feature/learning/src/test/kotlin",
                     "feature/trajectory/src/main/kotlin", "feature/trajectory/src/test/kotlin",
                     "feature/power/src/main/kotlin", "feature/power/src/test/kotlin",
                     "feature/quiz/src/main/kotlin", "feature/quiz/src/test/kotlin",
                     "feature/water/src/main/kotlin", "feature/water/src/test/kotlin",
                     "feature/laundry/src/main/kotlin", "feature/laundry/src/test/kotlin",
                     "feature/home/src/main/kotlin", "feature/home/src/test/kotlin",
                     "feature/cats/src/main/kotlin", "feature/cats/src/test/kotlin",
                     "feature/map/src/main/kotlin", "feature/map/src/test/kotlin",
                     ".github/workflows", "scripts", "docs", "docs/images", "server-go",
                     "server-go/internal", "server-go/migrations", "server-go/web", "server-go/deploy")
    check("required Android and Go modules/directories exist",
          all(os.path.isdir(os.path.join(ROOT, d)) for d in required_dirs))
    for forbidden in ("map-collector", "server", "tests", "local-private", "dist",
                      "artifacts", "backups", "app/src/developerOnly", "app/src/debug",
                      "app/src/nativeProof", "app/src/androidTest", "verify.py", "verify_public.py",
                      "scripts/campus-map", "scripts/export_public.py", "AGENTS.md", "开发规范.md",
                      "server-go/.tmp", "server-go/dist", "server-go/bin", "server-go/data",
                      "server-go/docs", "server-go/scripts", "server-go/deploy/prod",
                      "server-go/deploy/linux-isolated-test", "server-go/deploy/go-build.sh",
                      "server-go/deploy/verify-linux.sh", "server-go/deploy/package-isolated.sh",
                      "server-go/deploy/package-production.sh", "server-go/deploy/migrate-legacy.sh",
                      "server-go/cmd/legacy-migrate", "server-go/cmd/rollback-export",
                      "server-go/internal/legacymigrate", "server-go/internal/rollback",
                      "server-go/tests/testdata"):
        check("forbidden path absent: " + forbidden, not exists(forbidden))
    settings = read("settings.gradle")
    public_modules = (":app", ":native-shared", ":map-core", ":core:designsystem",
                      ":core:model", ":core:network", ":core:qr", ":core:testing", ":feature:hot",
                      ":feature:catalogue", ":feature:library", ":feature:feedback", ":feature:timetable",
                      ":feature:academic", ":feature:learning", ":feature:trajectory", ":feature:power", ":feature:quiz", ":feature:water", ":feature:laundry", ":feature:home", ":feature:cats", ":feature:map")
    check("settings includes the required public modules",
          all(m in settings for m in public_modules)
          and all(m not in settings for m in (":map-collector", "server")))
    gradle = read("app/build.gradle")
    check("app consumes the personal library module",
          "implementation project(':feature:library')" in gradle)
    check("app consumes the shared QR module",
          "implementation project(':core:qr')" in gradle)
    check("app consumes the feedback module",
          "implementation project(':feature:feedback')" in gradle)
    check("app consumes the timetable module",
          "implementation project(':feature:timetable')" in gradle)
    check("app consumes the academic module",
          "implementation project(':feature:academic')" in gradle)
    check("app consumes the learning module",
          "implementation project(':feature:learning')" in gradle)
    check("app consumes the trajectory module",
          "implementation project(':feature:trajectory')" in gradle)
    check("app consumes the power module",
          "implementation project(':feature:power')" in gradle)
    check("app consumes the water module",
          "implementation project(':feature:water')" in gradle)
    check("app consumes the quiz module",
          "implementation project(':feature:quiz')" in gradle)
    check("app consumes the laundry module",
          "implementation project(':feature:laundry')" in gradle)
    check("app consumes the home module",
          "implementation project(':feature:home')" in gradle)
    check("app consumes the cats module",
          "implementation project(':feature:cats')" in gradle)
    check("app consumes the map module",
          "implementation project(':feature:map')" in gradle)
    check("app/build.gradle is public-adapted",
          'debug.kotlin.srcDir("src/perf/kotlin")' in gradle
          and "src/developerOnly" not in gradle and "src/debug/kotlin" not in gradle
          and "map-collector" not in gradle and "nynuNativePreview" not in gradle
          and "nynuFormalPackageProof" not in gradle)
    check("version 0.3.1 (versionCode 12), applicationId cn.nynu.campus",
          re.search(r"applicationId\s+'cn\.nynu\.campus'", gradle) is not None
          and re.search(r"versionCode\s+12\b", gradle) is not None
          and re.search(r"versionName\s+'0\.3\.1'", gradle) is not None)

    # Required build inputs for R8 (perf/release) and Room migration verification.
    proguard_path = os.path.join(ROOT, "app", "proguard-rules.pro")
    proguard = io.open(proguard_path, encoding="utf-8").read() if os.path.isfile(proguard_path) else ""
    check("app/proguard-rules.pro present with WebView bridge / Room / SQLCipher keep rules",
          "proguardFiles" in gradle
          and "@android.webkit.JavascriptInterface <methods>" in proguard
          and "RoomDatabase" in proguard and "cn.nynu.campusdemo.**_Impl" in proguard
          and "net.zetetic.**" in proguard)
    schema_dir = os.path.join(ROOT, "app", "schemas", "cn.nynu.campusdemo.CampusDb")
    schema_files = sorted(os.listdir(schema_dir)) if os.path.isdir(schema_dir) else []
    schema_ok = schema_files == ["1.json", "2.json", "3.json", "4.json", "5.json"]
    if schema_ok:
        for version in range(1, 6):
            data = json.loads(io.open(os.path.join(schema_dir, "%d.json" % version), encoding="utf-8").read())
            db = data.get("database", {})
            if db.get("version") != version:
                schema_ok = False
                break
    dirty_schema = [f for f in rel_files("app/schemas")
                    if f.endswith((".db", ".sqlite", ".sqlite3", ".wal", ".shm"))]
    check("Room schema history 1..5 exported as DDL-only JSON (no user data)",
          schema_ok and not dirty_schema, str((schema_files, dirty_schema)))
    ci = read(".github/workflows/public-ci.yml")
    verify_architecture(ci)
    check("public CI checks Debug on pushes and PRs, with full Android builds on manual runs",
          "scripts/verify_public.py --apk" in ci
          and "scripts/verify_ci_apks.py" in ci and exists("scripts/verify_ci_apks.py")
          and "tasks=(" in ci
          and all(t in ci.split("tasks=(", 1)[1].split(")", 1)[0].split()
                  for t in (":app:testDebugUnitTest", ":feature:hot:testDebugUnitTest",
                            ":feature:catalogue:testDebugUnitTest", ":feature:library:testDebugUnitTest",
                            ":feature:feedback:testDebugUnitTest",
                            ":feature:timetable:testDebugUnitTest",
                            ":feature:academic:testDebugUnitTest",
                            ":feature:learning:testDebugUnitTest",
                            ":feature:trajectory:testDebugUnitTest",
                            ":feature:power:testDebugUnitTest",
                            ":feature:quiz:testDebugUnitTest",
                            ":feature:water:testDebugUnitTest",
                            ":feature:laundry:testDebugUnitTest",
                            ":feature:home:testDebugUnitTest",
                            ":feature:cats:testDebugUnitTest",
                            ":feature:map:testDebugUnitTest",
                            ":core:model:testDebugUnitTest", ":core:network:testDebugUnitTest",
                            ":core:qr:testDebugUnitTest",
                            ":app:assembleDebug", ":app:lintDebug"))
          and "workflow_dispatch:" in ci
          and "github.event_name == 'workflow_dispatch'" in ci
          and re.search(r'if \[\[ "\$FULL_ANDROID_CHECKS" == true \]\]; then\s+'
                        r'tasks\+=\(:app:assemblePerf :app:assembleRelease\)', ci) is not None
          and ":app:printApkVersions" in ci and "map-collector" not in ci)
    check("public CI uploads catalogue test reports", "feature/catalogue/build/reports/tests/" in ci)
    check("public CI uploads personal library test reports", "feature/library/build/reports/tests/" in ci)
    check("public CI uploads feedback test reports", "feature/feedback/build/reports/tests/" in ci)
    check("public CI uploads timetable test reports", "feature/timetable/build/reports/tests/" in ci)
    check("public CI uploads academic test reports", "feature/academic/build/reports/tests/" in ci)
    check("public CI uploads learning test reports", "feature/learning/build/reports/tests/" in ci)
    check("public CI uploads trajectory test reports", "feature/trajectory/build/reports/tests/" in ci)
    check("public CI uploads power test reports", "feature/power/build/reports/tests/" in ci)
    check("public CI uploads water test reports", "feature/water/build/reports/tests/" in ci)
    check("public CI uploads quiz test reports", "feature/quiz/build/reports/tests/" in ci)
    check("public CI uploads laundry test reports", "feature/laundry/build/reports/tests/" in ci)
    check("public CI uploads home test reports", "feature/home/build/reports/tests/" in ci)
    check("public CI uploads cats test reports", "feature/cats/build/reports/tests/" in ci)
    check("public CI uploads map test reports", "feature/map/build/reports/tests/" in ci)
    check("public CI uploads shared QR test reports", "core/qr/build/reports/tests/" in ci)
    check("shared QR module ships its capture activity, layouts and manifest entry",
          exists("core/qr/src/main/kotlin/cn/nynu/campusdemo/feature/qr/QrCaptureActivity.kt")
          and exists("core/qr/src/main/kotlin/cn/nynu/campusdemo/feature/qr/QrImage.kt")
          and exists("core/qr/src/main/kotlin/cn/nynu/campusdemo/feature/qr/QrScanner.kt")
          and exists("core/qr/src/main/res/layout/qr_capture.xml")
          and exists("core/qr/src/main/res/layout/qr_scanner_view.xml")
          and 'android:name="cn.nynu.campusdemo.feature.qr.QrCaptureActivity"' in read("core/qr/src/main/AndroidManifest.xml")
          and "com.journeyapps.barcodescanner.DecoratedBarcodeView" in read("core/qr/src/main/res/layout/qr_capture.xml"))

    # Public source isolation.
    check("Android production source and sample assets exist",
          exists("app/src/main/kotlin/cn/nynu/campusdemo/host/CampusActivity.kt")
          and exists("app/src/main/AndroidManifest.xml")
          and exists("app/src/main/assets/campus-map-sample/campus-map/manifest.json"))
    main_src = "\n".join(io.open(os.path.join(ROOT, f), encoding="utf-8", errors="ignore").read()
                         for f in rel_files("app/src/main") + rel_files("feature/map/src/main") if f.endswith((".kt", ".xml")))
    check("release shows HD entry behind local login gate and uses G14 device token contract",
          "onlineHdDownloadEntryEnabled(): Boolean = true" in main_src
          and "hdServiceOpen" not in main_src
          and "HdAuthTokenProvider" in main_src and "CatInstallationBinding" in main_src
          and "hd_download_disabled" in main_src and "hd_store_unconfigured" in main_src
          and "hdState.realAvailable" in main_src)
    forbidden_markers = ("HdDebugFixtureTransport", "HdDebugTestHooks", "HdDebugHooksInitProvider",
                         "hd_test_identity", "z20-fixture01", "NativePreviewActivity")
    tree_files = [f for f in rel_files(".") if not f.startswith(".git/")]
    text_hits = []
    for f in tree_files:
        if f in ("scripts/verify_public.py", ".github/workflows/public-ci.yml"):
            continue
        if f.endswith(TEXT_SUFFIXES):
            try:
                text = io.open(os.path.join(ROOT, f), encoding="utf-8", errors="ignore").read()
            except OSError:
                continue
            for marker in forbidden_markers:
                if marker in text:
                    text_hits.append(f + ":" + marker)
    check("no debug-only preview/fixture/test-identity markers in public tree", not text_hits, str(text_hits[:3]))
    real_markers = ("navigation-v2.json", "entrances-v1.json", "collection-v1.json", "roof-corrections.json")
    bad_assets = [f for f in tree_files if any(f.endswith(m) for m in real_markers)
                  or f.startswith("app/src/main/assets/campus-map/")
                  or re.search(r"/point_W\d+\.(jpg|jpeg|png|webp)$", f, re.I)
                  or re.search(r"/assets/collector/", "/" + f)
                  or f.endswith((".zip", ".apk", ".aab", ".db", ".sqlite", ".sqlite3", ".jks", ".keystore",
                                 ".log", ".exe", ".dll", ".dylib", ".so", ".bin", ".pyc", ".bak"))]
    check("no real map/collector/private artifacts or compiled archives in public tree",
          not bad_assets, str(bad_assets[:4]))
    verify_sample_map()
    verify_server_go(tree_files, ci)

    # Secrets / personal paths across Android, docs and Go text.
    secret_pat = re.compile(
        r"(?i)(-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----"
        r"|C:/Users/|C:\\\\Users\\\\|/Users/[A-Za-z0-9_-]+/|WorkBuddy/"
        r"|/home/[A-Za-z0-9_-]+/|AKIA[0-9A-Z]{16}|gh[pousr]_[A-Za-z0-9]{20,})")
    leaks = []
    for f in tree_files:
        if f in ("gradlew.bat", "scripts/verify_public.py"):
            continue
        if f.endswith(TEXT_SUFFIXES) or os.path.basename(f) in (".gitignore", ".gitattributes"):
            try:
                text = io.open(os.path.join(ROOT, f), encoding="utf-8", errors="ignore").read()
            except OSError:
                continue
            # This literal CI artifact path is relative to the checkout, not /home/<user>/.
            if f == ".github/workflows/public-ci.yml":
                text = text.replace("feature/home/build/reports/tests/", "feature/HOME_MODULE_REPORTS")
            if f == "scripts/check_kotlin_boundaries.py":
                text = text.replace("feature/home/src/main/kotlin", "feature/HOME_MODULE_SOURCE")
            if secret_pat.search(text):
                leaks.append(f)
    check("no personal absolute paths / private keys / real cloud tokens in public text files",
          not leaks, str(leaks[:4]))

    # Curated docs, rendered screenshots and relative links.
    allowed_docs = {
        "README.md", "CHANGELOG.md",
        "docs/README.md", "docs/从源码构建与验证.md", "docs/KOTLIN_PROJECT_LAYOUT.md",
        "docs/服务端接口总览.md", "docs/咪咪原生HTTP接口契约.md", "docs/历史版本与兼容性.md",
        "docs/接口逆向与致谢.md",
        "docs/Windows管理API.md", "docs/Windows管理API-联调交接.md", "docs/openapi-admin-api.yaml",
        "docs/images/home-preview.png",
        "docs/images/timetable-preview.png",
        "docs/images/laundry-preview.png",
    }
    actual_docs = {f for f in tree_files if f.startswith("docs/")}
    expected_docs = {f for f in allowed_docs if f.startswith("docs/")}
    check("docs contains only curated public reference files and three simulated previews",
          actual_docs == expected_docs, "extra=%s missing=%s" % (sorted(actual_docs - expected_docs)[:5], sorted(expected_docs - actual_docs)[:5]))
    readme = read("README.md")
    first_screen = readme.split("## 0.3.1", 1)[0]
    check("README first screen retains school/product keywords and explains unofficial Kotlin/Compose/Go/SQLite project",
          all(word in first_screen for word in ("南阳师范学院", "南阳师范", "NYNU", "南师一览", "非官方",
                                                "Kotlin", "Jetpack Compose", "Go", "SQLite"))
          and "NYNU-Campus-Kotlin/releases/latest" in first_screen)
    check("README has concise Quick Start for both Android and Go",
          "## 快速开始" in readme and "### Android 客户端" in readme and "### Go 服务端" in readme
          and "assembleDebug" in readme and "go run ./cmd/migrate" in readme
          and "go run ./cmd/campus -migrate" in readme and "server-go/README.md" in readme)
    check("README has no removed-module references or broken guidance",
          all(word not in readme for word in ("map-collector", "采集助手", "server/README", "python verify_public.py",
                                               "本仓库只包含 Android 主应用", "cats-preview.png"))
          and "scripts/verify_public.py" in readme)
    screenshots = re.findall(r'<img\s+[^>]*src="(docs/images/[^"]+)"', readme)
    expected_images = {"docs/images/home-preview.png", "docs/images/timetable-preview.png", "docs/images/laundry-preview.png"}
    check("README references only the three curated simulated screenshots, each once, as valid PNG",
          set(screenshots) == expected_images and len(screenshots) == 3
          and all(exists(f) and check_screenshot(f) == (1080, 2400) for f in screenshots),
          str(screenshots))
    check("cats-preview (not part of the three simulated screenshots) is absent from public repo",
          not exists("docs/images/cats-preview.png") and "cats-preview" not in readme)
    broken = []
    links = 0
    for f in tree_files:
        if not f.endswith(".md"):
            continue
        text = io.open(os.path.join(ROOT, f), encoding="utf-8", errors="ignore").read()
        for m in re.finditer(r"(?<!!)\[[^\]]*\]\(([^)]+)\)", text):
            target = m.group(1).strip()
            if target.startswith(("http://", "https://", "mailto:", "#")):
                continue
            path = target.split("#")[0]
            if not path:
                continue
            links += 1
            if not os.path.exists(os.path.normpath(os.path.join(ROOT, os.path.dirname(f), path))):
                broken.append((f, target))
    check("all relative Markdown links resolve (%d checked)" % links, not broken, str(broken[:4]))
    license_text = read("LICENSE")
    check("existing GPLv3 LICENSE retained for combined Android + Go source",
          "GNU GENERAL PUBLIC LICENSE" in license_text[:200] and "Version 3, 29 June 2007" in license_text[:200]
          and "GNU GPL v3.0" in readme)
    check(".gitignore excludes Go runtime data, manifests and local build outputs",
          all(s in read(".gitignore") for s in ("/server-go/data/", "/server-go/bin/", "/server-go/dist/",
                                                 "/server-go/.tmp/", "/server-go/update*.json")))
    check(".gitattributes keeps Go sources in LF for reproducible gofmt on Windows and Linux",
          all(s in read(".gitattributes").splitlines() for s in ("*.go text eol=lf", "*.mod text eol=lf",
                                                                 "*.sum text eol=lf", "server-go/** text eol=lf")))

    if args.apk:
        verify_apk(args.apk)

    print()
    if FAILURES:
        print("FAILED %d checks: %s" % (len(FAILURES), ", ".join(FAILURES)))
        return 1
    print("all public checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
