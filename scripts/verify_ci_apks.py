"""Check the APKs produced by the public GitHub Actions workflow."""

import json
import os
from pathlib import Path
import re
import subprocess
import sys


def main(build_log: Path) -> None:
    prefix = "NYNU_APK_VERSIONS="
    records = [
        line.removeprefix(prefix)
        for line in build_log.read_text(encoding="utf-8").splitlines()
        if line.startswith(prefix)
    ]
    if len(records) != 1:
        raise SystemExit("Expected one NYNU_APK_VERSIONS record from Gradle")
    expected = json.loads(records[0])
    build_tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0"
    aapt2 = build_tools / ("aapt2.exe" if os.name == "nt" else "aapt2")
    outputs = Path("app/build/outputs")
    apks = {"debug": outputs / "apk/debug/app-debug.apk"}
    full = os.environ.get("FULL_ANDROID_CHECKS") == "true"
    if full:
        apks.update(
            perf=outputs / "apk/perf/app-perf.apk",
            release=outputs / "apk/release/app-release-unsigned.apk",
        )

    for variant, apk in apks.items():
        badging = subprocess.check_output([aapt2, "dump", "badging", apk], encoding="utf-8")
        match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",
                          badging, re.MULTILINE)
        if match is None:
            raise SystemExit(f"{variant}: cannot parse package metadata from {apk}")
        package_id, version_code, version_name = match.groups()
        actual = {"applicationId": package_id, "versionCode": int(version_code), "versionName": version_name}
        if actual != expected.get(variant):
            raise SystemExit(f"{variant}: expected {expected.get(variant)}, got {actual}")
        print(f"{variant}: {actual['applicationId']} {actual['versionCode']} {actual['versionName']} OK")

    if full:
        activity = "cn.nynu.campusdemo.CampusActivity"
        keep_rule = f"{activity} -> {activity}:"
        for variant in ("perf", "release"):
            mapping = outputs / "mapping" / variant / "mapping.txt"
            with mapping.open(encoding="utf-8") as lines:
                if not any(line.rstrip() == keep_rule for line in lines):
                    raise SystemExit(f"{variant}: R8 mapping does not retain {activity}")
            print(f"{variant}: R8 retains {activity}")
        if "net.zetetic" not in Path("app/proguard-rules.pro").read_text(encoding="utf-8"):
            raise SystemExit("SQLCipher R8 rules are missing")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
