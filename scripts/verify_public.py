#!/usr/bin/env python3
"""Public main-app repository checks (no private data, no server/collector, no real map).

Usage:  python scripts/verify_public.py [--apk <built-debug-apk>]
"""
import argparse
import hashlib
import io
import json
import os
import re
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FAILURES = []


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
    with io.open(os.path.join(ROOT, rel), encoding="utf-8") as fh:
        return fh.read()


def exists(rel):
    return os.path.exists(os.path.join(ROOT, rel))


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


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", help="Optional built sample Debug APK to inspect")
    args = ap.parse_args()

    # Layout and Gradle dependencies
    required_dirs = ("app", "core/designsystem", "map-core", "native-shared", "gradle/wrapper",
                     ".github/workflows", "scripts", "docs", "docs/images")
    check("required main-app modules exist", all(os.path.isdir(os.path.join(ROOT, d)) for d in required_dirs))
    for forbidden in ("map-collector", "server", "server-go", "tests", "local-private", "dist",
                      "artifacts", "backups", "app/src/developerOnly", "app/src/debug",
                      "app/src/nativeProof", "app/src/androidTest", "verify.py", "verify_public.py",
                      "scripts/campus-map", "scripts/export_public.py", "开发规范.md"):
        check("forbidden path absent: " + forbidden, not exists(forbidden))
    settings = read("settings.gradle")
    check("settings includes only app dependencies",
          all(m in settings for m in (":app", ":native-shared", ":map-core", ":core:designsystem"))
          and all(m not in settings for m in (":map-collector", "server")))
    gradle = read("app/build.gradle")
    check("app/build.gradle is public-adapted",
          'debug.kotlin.srcDir("src/perf/kotlin")' in gradle
          and "src/developerOnly" not in gradle and "src/debug/kotlin" not in gradle
          and "map-collector" not in gradle and "nynuNativePreview" not in gradle
          and "nynuFormalPackageProof" not in gradle)
    check("version 0.2.0 (versionCode 4), applicationId cn.nynu.campus",
          re.search(r"applicationId\s+'cn\.nynu\.campus'", gradle) is not None
          and re.search(r"versionCode\s+4\b", gradle) is not None
          and re.search(r"versionName\s+'0\.2\.0'", gradle) is not None)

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
    check("public CI present with main-app Debug/Perf/Release tasks",
          "scripts/verify_public.py" in ci
          and ":app:testDebugUnitTest" in ci
          and ":app:assembleDebug" in ci and ":app:assemblePerf" in ci
          and ":app:assembleRelease" in ci
          and "map-collector" not in ci)

    # Public source isolation
    check("production source and sample assets exist",
          exists("app/src/main/kotlin/cn/nynu/campusdemo/host/CampusActivity.kt")
          and exists("app/src/main/AndroidManifest.xml")
          and exists("app/src/main/assets/campus-map-sample/campus-map/manifest.json"))
    main_src = "\n".join(io.open(os.path.join(ROOT, f), encoding="utf-8", errors="ignore").read()
                         for f in rel_files("app/src/main") if f.endswith((".kt", ".xml")))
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
        if f.endswith((".kt", ".java", ".js", ".xml", ".gradle", ".json", ".md", ".py", ".yml", ".txt")):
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
                  or f.endswith((".zip", ".apk", ".aab", ".db", ".sqlite3", ".jks", ".keystore", ".log"))]
    check("no real map/collector/private artifacts or archives in public tree",
          not bad_assets, str(bad_assets[:4]))
    verify_sample_map()

    # Secrets / personal paths
    secret_pat = re.compile(r"(BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|C:/Users/|C:\\\\Users\\\\|/Users/[A-Za-z0-9_-]+/|WorkBuddy/)")
    leaks = []
    for f in tree_files:
        if f in ("gradlew.bat", "scripts/verify_public.py"):
            continue
        if f.endswith((".kt", ".java", ".js", ".xml", ".gradle", ".json", ".md", ".py", ".yml", ".txt", ".properties", ".pro")):
            try:
                text = io.open(os.path.join(ROOT, f), encoding="utf-8", errors="ignore").read()
            except OSError:
                continue
            if secret_pat.search(text):
                leaks.append(f)
    check("no personal absolute paths / private keys in public text files", not leaks, str(leaks[:4]))

    # Curated docs and relative links
    allowed_docs = {
        "README.md", "CHANGELOG.md",
        "docs/README.md", "docs/从源码构建与验证.md", "docs/KOTLIN_PROJECT_LAYOUT.md",
        "docs/服务端接口总览.md", "docs/咪咪原生HTTP接口契约.md", "docs/历史版本与兼容性.md",
        "docs/接口逆向与致谢.md",
        "docs/images/home-preview.png",
        "docs/images/timetable-preview.png",
        "docs/images/laundry-preview.png",
        "docs/images/cats-preview.png",
    }
    actual_docs = {f for f in tree_files if f.startswith("docs/")}
    expected_docs = {f for f in allowed_docs if f.startswith("docs/")}
    check("docs contains only curated public reference files", actual_docs == expected_docs,
          "extra=%s missing=%s" % (sorted(actual_docs - expected_docs)[:5], sorted(expected_docs - actual_docs)[:5]))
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
    readme = read("README.md")
    check("README has no removed-module references or broken links",
          all(word not in readme for word in ("map-collector", "采集助手", "server/README", "python verify_public.py"))
          and "scripts/verify_public.py" in readme)
    screenshots = re.findall(r'<img\s+[^>]*src="(docs/images/[^"]+)"', readme)
    expected_images = {f for f in expected_docs if f.startswith("docs/images/")}
    check("README references each curated screenshot exactly once",
          set(screenshots) == expected_images and len(screenshots) == len(expected_images)
          and all(exists(f) for f in screenshots))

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
