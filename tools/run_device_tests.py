"""Run and audit Android instrumentation tests on a connected device.

Gradle's MIUI install path can exit zero while the test APK was never installed.
This runner installs both APKs explicitly (using root when available), executes
``am instrument``, and audits the streamed result before writing a JUnit XML.
Only the project package (com.shuli.reader) and its test package are touched.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import xml.sax.saxutils as saxutils

ROOT = Path(__file__).resolve().parents[1]
APP_ID = "com.shuli.reader"
TEST_ID = "com.shuli.reader.test"
RUNNER = f"{TEST_ID}/androidx.test.runner.AndroidJUnitRunner"
APP_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
TEST_APK = ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"


class DeviceRunError(RuntimeError):
    pass


def run(command: list[str], *, check: bool = False) -> subprocess.CompletedProcess:
    result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8", errors="replace")
    if check and result.returncode != 0:
        raise DeviceRunError(f"command failed ({result.returncode}): {' '.join(command)}\n{result.stdout}")
    return result


def adb(serial: str, *args: str, check: bool = False) -> str:
    result = run(["adb", "-s", serial, *args], check=check)
    return result.stdout


def connected_device() -> str:
    result = run(["adb", "devices", "-l"], check=True)
    devices = []
    for line in result.stdout.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            devices.append(parts[0])
    requested = os.getenv("ANDROID_SERIAL")
    if requested:
        if requested not in devices:
            raise DeviceRunError(f"ANDROID_SERIAL={requested} is not an online device: {devices}")
        return requested
    if not devices:
        raise DeviceRunError("No online Android device. adb devices -l returned:\n" + result.stdout)
    if len(devices) > 1:
        raise DeviceRunError(f"Multiple devices online {devices}; set ANDROID_SERIAL to choose one")
    return devices[0]


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(1 << 20):
            digest.update(chunk)
    return digest.hexdigest()


def has_root(serial: str) -> bool:
    try:
        return "uid=0" in adb(serial, "shell", "su -c id")
    except Exception:
        return False


def install(serial: str, apk: Path) -> None:
    if not apk.is_file():
        raise DeviceRunError(f"APK not found: {apk}; run with --build or build debug APKs first")
    remote = f"/data/local/tmp/{apk.name}"
    push = adb(serial, "push", str(apk), remote)
    if has_root(serial):
        output = adb(serial, "shell", f"su -c 'pm install -r -t {remote}'")
    else:
        output = adb(serial, "install", "-r", "-t", str(apk))
    if "Success" not in output:
        raise DeviceRunError(f"APK install failed for {apk.name}:\n{push}\n{output}")


def parse_results(output: str) -> dict[str, dict]:
    """Parse AndroidJUnitRunner status blocks into test key -> result."""
    results: dict[str, dict] = {}
    current: dict[str, str] = {}
    for raw in output.splitlines():
        line = raw.strip()
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            current[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            try:
                code = int(line.split(":", 1)[1].strip())
            except ValueError:
                code = -999
            if code != 1 and "class" in current and "test" in current:
                key = f"{current['class']}.{current['test']}"
                results[key] = {"code": code, "status": "passed" if code == 0 else "failed"}
            current = {}
    return results


def audit_instrumentation(output: str, expect: list[str] | None = None) -> dict:
    if "INSTRUMENTATION_RESULT: shortMsg=Process crashed" in output:
        raise DeviceRunError("Instrumentation process crashed; this is not a passing device report")
    results = parse_results(output)
    if not results:
        raise DeviceRunError("No executed test methods found in instrumentation output")
    failed = [name for name, result in results.items() if result["status"] != "passed"]
    if failed:
        raise DeviceRunError("Device test failures: " + ", ".join(failed))
    ok = re.search(r"OK \((\d+) tests?\)", output)
    if not ok:
        raise DeviceRunError("Missing final 'OK (N tests)' marker; device suite did not finish proof of execution")
    declared = int(ok.group(1))
    if declared < 1 or declared < len(results):
        raise DeviceRunError(f"Reported OK count {declared} does not cover {len(results)} executed test method(s)")
    for wanted in expect or []:
        if not any(name == wanted or name.endswith("." + wanted) for name in results):
            raise DeviceRunError(f"Expected device test did not run: {wanted}")
    return {"tests": len(results), "failureCount": 0, "passed": results, "okCount": declared}


def xml_report(class_name: str, output: str, results: dict, timestamp: str) -> str:
    rows = []
    for name, result in sorted(results.items()):
        method = name.rsplit(".", 1)[-1]
        cls = name.rsplit(".", 1)[0]
        if result["status"] == "passed":
            rows.append(f'  <testcase name="{saxutils.escape(method)}" classname="{saxutils.escape(cls)}" time="0.0"/>')
        else:
            rows.append(
                f'  <testcase name="{saxutils.escape(method)}" classname="{saxutils.escape(cls)}" time="0.0">'
                f'<failure message="device test failed">{saxutils.escape(output)}</failure></testcase>'
            )
    safe_output = output.replace("]]>", "]]]]><![CDATA[>")
    return "\n".join([
        '<?xml version="1.0" encoding="UTF-8"?>',
        f'<testsuite name="{saxutils.escape(class_name)}" tests="{len(results)}" skipped="0" '
        f'failures="0" errors="0" timestamp="{timestamp}" hostname="android-device" time="0.0">',
        "  <properties/>",
        *rows,
        f"  <system-out><![CDATA[{safe_output}]]></system-out>",
        "  <system-err><![CDATA[]]></system-err>",
        "</testsuite>",
    ]) + "\n"


def device_info(serial: str) -> dict:
    def prop(name: str) -> str:
        return adb(serial, "shell", "getprop", name).strip()
    packages = adb(serial, "shell", "pm", "list", "packages").splitlines()
    instrumentation = adb(serial, "shell", "pm", "list", "instrumentation").splitlines()
    if f"package:{APP_ID}" not in packages:
        raise DeviceRunError(f"Target package {APP_ID} is not installed")
    if not any(RUNNER in line for line in instrumentation):
        raise DeviceRunError(f"Test runner {RUNNER} is not installed")
    return {
        "serial": serial,
        "model": prop("ro.product.model"),
        "sdk": prop("ro.build.version.sdk"),
        "fingerprint": prop("ro.build.fingerprint"),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", action="store_true", help="Build debug + androidTest APKs first")
    parser.add_argument("--class", dest="test_class", default="com.shuli.reader.device.ReaderDeviceSuiteTest")
    parser.add_argument("--expect", action="append", default=[], help="Required test method (may repeat)")
    parser.add_argument("--skip-install", action="store_true")
    args = parser.parse_args()

    started = datetime.now(timezone.utc)
    archive = ROOT / "build" / "acceptance" / f"{started.strftime('%Y%m%dT%H%M%SZ')}-device-{args.test_class.rsplit('.', 1)[-1]}"
    archive.mkdir(parents=True, exist_ok=True)
    try:
        serial = connected_device()
        if args.build:
            build = run([
                str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")),
                ":app:assembleDebug", ":app:assembleDebugAndroidTest", "--console=plain",
            ])
            (archive / "build.log").write_text(build.stdout, encoding="utf-8")
            if build.returncode != 0:
                raise DeviceRunError("Gradle assemble failed:\n" + build.stdout[-4000:])
        if not args.skip_install:
            install(serial, APP_APK)
            install(serial, TEST_APK)
        info = device_info(serial)
        run(["adb", "-s", serial, "shell", "input", "keyevent", "224"])
        run(["adb", "-s", serial, "shell", "wm", "dismiss-keyguard"])
        command = ["shell", "am", "instrument", "-w", "-r", "-e", "class", args.test_class, RUNNER]
        output = adb(serial, *command)
        (archive / "instrumentation.log").write_text(output, encoding="utf-8")
        print(output, flush=True)
        summary = audit_instrumentation(output, args.expect)
        results = summary["passed"]
        timestamp = started.strftime("%Y-%m-%dT%H:%M:%S.") + f"{started.microsecond // 1000:03d}Z"
        report = archive / f"TEST-{args.test_class}.xml"
        report.write_text(xml_report(args.test_class, output, results, timestamp), encoding="utf-8")
        metadata = {
            "startedAt": started.isoformat(),
            "device": info,
            "command": " ".join(["adb", "-s", serial, *command]),
            "expected": args.expect,
            "tests": sorted(results),
            "appApkSha256": sha256(APP_APK),
            "testApkSha256": sha256(TEST_APK),
            "report": str(report),
        }
        (archive / "metadata.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"DEVICE REPORT: {report}", flush=True)
        return 0
    except DeviceRunError as exc:
        (archive / "error.txt").write_text(str(exc) + "\n", encoding="utf-8")
        print(f"DEVICE AUDIT FAILED: {exc}", flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
