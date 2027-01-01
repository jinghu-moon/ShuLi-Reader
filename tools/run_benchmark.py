"""Run and audit the A06 first-screen / page-turn Macrobenchmark on a connected device.

The runner:
  1. builds the release-like, profileable app APK and the :benchmark test APK;
  2. installs both (root ``pm install`` first, falling back to ``adb install``);
  3. generates a self-authored synthetic TXT and deploys it into the app's cache dir;
  4. runs each Macrobenchmark test separately with ``am instrument`` and archives
     the instrumentation log, ``benchmarkData.json`` and the probe readings JSON;
  5. audits that a real test ran, a readable page (non-empty text + source range) was
     reached, frames/startup metrics exist, and no synthetic body text leaked into
     the archived logs/reports.

Benchmark library ART compilation reset is disabled via
``androidx.benchmark.compilation.enabled=false`` because MIUI (M2012K11AC, API 33)
rejects the shell-side uninstall/reinstall it performs (INSTALL_FAILED_USER_RESTRICTED).
The existing installed ART state is therefore measured; this is recorded in the report.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP_ID = "com.shuli.reader"
BENCH_ID = "com.shuli.reader.benchmark"
RUNNER = f"{BENCH_ID}/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = f"{BENCH_ID}.ReaderStartupBenchmarkTest"
APP_APK = ROOT / "app/build/outputs/apk/release/app-release.apk"
BENCH_APK = ROOT / "benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk"
SAMPLE_NAME = "shuli-a06-synthetic.txt"
SAMPLE_REMOTE = f"/data/local/tmp/{SAMPLE_NAME}"
APP_SAMPLE_PATH = f"/data/data/{APP_ID}/cache/{SAMPLE_NAME}"
MEDIA_DIR = f"/sdcard/Android/media/{BENCH_ID}"
BENCH_DATA_REMOTE = f"{MEDIA_DIR}/{BENCH_ID}-benchmarkData.json"
READINGS_DIR = f"/sdcard/Android/data/{BENCH_ID}/files/a06"

PROBE_TESTS = (
    "coldImportToFirstReadablePage",
    "firstInteractiveFrameIsMeasured",
    "hotResumeFirstReadablePage",
)
PAGE_TURN_TEST = "pageTurnFrameTimingBaseline"
ALL_TESTS = PROBE_TESTS + (PAGE_TURN_TEST,)
TOUCH_TRACE_METRIC = "ShuliReader.Bench.TouchToReadableFirstMs"
PAGE_COMMIT_METRIC = "ShuliReader.Reader.PageCommitCount"
BENCHMARK_ARGS = {"androidx.benchmark.compilation.enabled": "false"}


class RunnerError(RuntimeError):
    pass


# ---------------------------------------------------------------------------------------------
# Synthetic sample (self-authored; no real book text)
# ---------------------------------------------------------------------------------------------
_SENTENCES = (
    "江水平静，船灯初上，远处的钟声掠过河面。",
    "她抬头望向远山，风从渡口吹来，衣角轻轻作响。",
    "石阶上的青苔还带着夜里的湿气，脚步放得很轻。",
    "茶铺的灯亮到很晚，掌柜把最后一张桌子擦净。",
    "归途要穿过一片竹林，雨点落在叶上，声音细密。",
    "他说，等春天河水涨起来，就把旧船重新修好。",
)


def synthetic_sentences_for_privacy_audit() -> list[str]:
    return list(_SENTENCES)


def build_sample_text(chapters: int = 2, paragraphs_per_chapter: int = 400) -> str:
    """Build original synthetic prose with two chapter headings (~57k chars)."""
    if chapters < 1 or paragraphs_per_chapter < 1:
        raise ValueError("chapters and paragraphs_per_chapter must be positive")
    titles = ["第一章 渡口", "第二章 归途", "第三章 晨雾", "第四章 远帆"]
    lines: list[str] = []
    for chapter in range(chapters):
        lines.append(titles[chapter % len(titles)])
        for index in range(1, paragraphs_per_chapter + 1):
            sentence = "".join(
                _SENTENCES[(index + offset + chapter) % len(_SENTENCES)] for offset in range(3)
            )
            lines.append(f"{sentence}第{index}段。")
    return "\n".join(lines) + "\n"


# ---------------------------------------------------------------------------------------------
# Pure audits (unit-tested without a device)
# ---------------------------------------------------------------------------------------------
def _is_number(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def _has_runs(metric: object) -> bool:
    return isinstance(metric, dict) and isinstance(metric.get("runs"), list) and len(metric["runs"]) > 0


def audit_readings(data: object, test: str, *, iterations: int) -> list[str]:
    """Reject a readings file that does not prove a readable page was reached each iteration."""
    errors: list[str] = []
    if not isinstance(data, dict):
        return [f"readings: missing or not an object for {test}"]
    if data.get("test") != test:
        errors.append(f"readings: test {data.get('test')!r} does not match {test}")
    if data.get("targetPackage") != APP_ID:
        errors.append(f"readings: targetPackage {data.get('targetPackage')!r} is not {APP_ID}")
    if data.get("iterations") != iterations:
        errors.append(f"readings: iterations {data.get('iterations')!r} != {iterations}")
    if data.get("readablePageReached") is not True:
        errors.append(
            "readings: readablePageReached is not true (a cover/placeholder cannot stop the clock)"
        )
    values = data.get("readingsMs")
    if not isinstance(values, list):
        errors.append("readings: readingsMs is not a list")
        values = []
    if test in PROBE_TESTS:
        samples = data.get("probeSamples")
        if samples != iterations:
            errors.append(
                f"readings: probeSamples {samples!r} != iterations {iterations} "
                "(every iteration must stop only on a readable page)"
            )
        if len(values) != iterations:
            errors.append(f"readings: {len(values)} probe timings != {iterations} iterations")
        for value in values:
            if not _is_number(value) or value <= 0:
                errors.append(f"readings: invalid probe timing {value!r}")
        ranges = data.get("nonEmptySourceRangeCount")
        if not isinstance(ranges, int) or ranges != samples or ranges <= 0:
            errors.append(
                f"readings: nonEmptySourceRangeCount {ranges!r} does not cover {samples!r} probe samples"
            )
        min_chars = data.get("minSourceChars")
        if not _is_number(min_chars) or min_chars < 1:
            errors.append(f"readings: minSourceChars {min_chars!r} must be >= 1")
    return errors


def _benchmark_entry(data: dict, test: str) -> dict | None:
    benchmarks = data.get("benchmarks")
    if not isinstance(benchmarks, list):
        return None
    matches = [b for b in benchmarks if isinstance(b, dict) and b.get("name") == test]
    return matches[-1] if matches else None


def audit_benchmark_data(
    data: object, test: str, *, iterations: int, turns: int | None = None
) -> list[str]:
    """Require the Macrobenchmark metrics that prove startup/frames/trace sections were sampled."""
    if not isinstance(data, dict):
        return [f"benchmarkData: missing or not an object for {test}"]
    entry = _benchmark_entry(data, test)
    if entry is None:
        return [f"benchmarkData: benchmark entry for {test} not found"]
    metrics = entry.get("metrics") if isinstance(entry.get("metrics"), dict) else {}
    sampled = entry.get("sampledMetrics") if isinstance(entry.get("sampledMetrics"), dict) else {}
    errors: list[str] = []
    if not _has_runs(metrics.get("frameCount")):
        errors.append("benchmarkData: frameCount missing (FrameTimingMetric did not sample frames)")
    if "frameDurationCpuMs" not in sampled and "frameDurationCpuMs" not in metrics:
        errors.append("benchmarkData: frameDurationCpuMs missing")
    if test in PROBE_TESTS:
        if not _has_runs(metrics.get("timeToInitialDisplayMs")):
            errors.append(
                "benchmarkData: timeToInitialDisplayMs missing (StartupTimingMetric not captured)"
            )
    if test == "firstInteractiveFrameIsMeasured":
        trace = metrics.get(TOUCH_TRACE_METRIC)
        if not _has_runs(trace):
            errors.append(f"benchmarkData: {TOUCH_TRACE_METRIC} missing")
        elif len(trace["runs"]) != iterations:
            errors.append(
                f"benchmarkData: {TOUCH_TRACE_METRIC} runs {len(trace['runs'])} != {iterations}"
            )
    if test == PAGE_TURN_TEST:
        commits = metrics.get(PAGE_COMMIT_METRIC)
        if not _has_runs(commits):
            errors.append(f"benchmarkData: {PAGE_COMMIT_METRIC} missing")
        else:
            total = sum(value for value in commits["runs"] if _is_number(value))
            if total < 1:
                errors.append(
                    f"benchmarkData: {PAGE_COMMIT_METRIC} is zero (no reader page was committed)"
                )
            elif turns is not None and total < iterations * turns:
                errors.append(
                    f"benchmarkData: {PAGE_COMMIT_METRIC} committed {int(total)} pages, "
                    f"expected at least {iterations * turns} ({iterations} iterations x {turns} turns)"
                )
    return errors


def audit_instrumentation_output(output: str, test: str) -> list[str]:
    errors: list[str] = []
    if "OK (1 test)" not in output:
        errors.append("instrumentation: missing final 'OK (1 test)' proof of execution")
    if "FAILURES!!!" in output or "Failures: 1" in output or "ReadableFrameTimeout" in output:
        errors.append("instrumentation: test reported a failure or placeholder timeout")
    if f"test={test}" not in output:
        errors.append(f"instrumentation: executed test {test} not found in output")
    return errors


def audit_privacy(archive: Path, fragments: list[str]) -> list[str]:
    """Reject archived text files containing synthetic body sentences (privacy regression guard)."""
    errors: list[str] = []
    for path in sorted(archive.rglob("*")):
        if not path.is_file():
            continue
        if path.name == "synthetic-sample.txt":
            continue
        if path.suffix.lower() in {".apk", ".png", ".jpg", ".jpeg", ".trace", ".perfetto-trace", ".zip"}:
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        for fragment in fragments:
            if fragment and fragment in text:
                errors.append(f"privacy: {path.name} contains a synthetic body fragment")
                break
    return errors


# ---------------------------------------------------------------------------------------------
# adb / Gradle helpers
# ---------------------------------------------------------------------------------------------
def run(command: list[str], *, timeout: float | None = 1800, cwd: Path | None = None,
        input_bytes: bytes | None = None) -> subprocess.CompletedProcess:
    return subprocess.run(
        command,
        cwd=str(cwd or ROOT),
        stdin=subprocess.DEVNULL if input_bytes is None else None,
        input=input_bytes,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        timeout=timeout,
    )


def text_of(result: subprocess.CompletedProcess) -> str:
    output = result.stdout
    if output is None:
        return ""
    return output.decode("utf-8", errors="replace") if isinstance(output, bytes) else output


def adb(serial: str, *args: str, timeout: float | None = 180) -> subprocess.CompletedProcess:
    return run(["adb", "-s", serial, *args], timeout=timeout)


def adb_text(serial: str, *args: str, timeout: float | None = 180) -> str:
    result = adb(serial, *args, timeout=timeout)
    if result.returncode != 0:
        raise RunnerError(f"adb failed ({result.returncode}): {' '.join(args)}\n{text_of(result)}")
    return text_of(result)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(1 << 20):
            digest.update(chunk)
    return digest.hexdigest()


def online_devices() -> list[str]:
    result = run(["adb", "devices", "-l"], timeout=30)
    devices = []
    for line in text_of(result).splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            devices.append(parts[0])
    return devices


def choose_device(requested: str | None) -> str:
    devices = online_devices()
    if requested:
        if requested not in devices:
            raise RunnerError(f"ANDROID_SERIAL/--serial {requested!r} is not online: {devices}")
        return requested
    env = os.getenv("ANDROID_SERIAL")
    if env:
        return choose_device(env)
    if "dc39c31d" in devices:
        return "dc39c31d"
    if len(devices) == 1:
        return devices[0]
    if not devices:
        raise RunnerError("No online Android device. adb devices -l returned none.")
    raise RunnerError(f"Multiple devices online {devices}; pass --serial")


def has_root(serial: str) -> bool:
    try:
        return "uid=0" in adb_text(serial, "shell", "su", "-c", "id", timeout=30)
    except RunnerError:
        return False


def device_info(serial: str) -> dict:
    def prop(name: str) -> str:
        try:
            return adb_text(serial, "shell", "getprop", name, timeout=30).strip()
        except RunnerError:
            return ""

    return {
        "serial": serial,
        "model": prop("ro.product.model"),
        "device": prop("ro.product.device"),
        "sdk": prop("ro.build.version.sdk"),
        "release": prop("ro.build.version.release"),
        "fingerprint": prop("ro.build.fingerprint"),
        "rootAvailable": has_root(serial),
    }


def install_apk(serial: str, apk: Path, use_root: bool) -> None:
    if not apk.is_file():
        raise RunnerError(f"APK not found: {apk}")
    remote = f"/data/local/tmp/{apk.name}"
    pushed = adb(serial, "push", str(apk), remote, timeout=300)
    if pushed.returncode != 0:
        raise RunnerError(f"adb push failed for {apk.name}: {text_of(pushed)}")
    if use_root:
        output = adb_text(serial, "shell", f"su -c 'pm install -r -t {remote}'", timeout=300)
    else:
        output = adb_text(serial, "install", "-r", "-t", str(apk), timeout=300)
    if "Success" not in output:
        raise RunnerError(f"APK install failed for {apk.name}: {output}")


def installed_app_state(serial: str) -> str:
    return adb_text(serial, "shell", "dumpsys package", APP_ID, timeout=60)


def assert_release_like_target(serial: str) -> str:
    state = installed_app_state(serial)
    flags = ""
    for line in state.splitlines():
        if "pkgFlags=" in line or "flags=" in line and "DEBUGGABLE" in line:
            flags = line.strip()
            break
    if "DEBUGGABLE" in state.split("versionName")[0] or "pkgFlags=[ DEBUGGABLE" in state:
        raise RunnerError(
            "Installed com.shuli.reader is a DEBUGGABLE build; refusing to record it as the "
            f"release-like benchmark target ({flags}). Reinstall {APP_APK.name} and rerun."
        )
    return flags or "release-like (no DEBUGGABLE flag)"


def deploy_sample(serial: str, local_sample: Path, use_root: bool) -> str:
    remote = adb(serial, "push", str(local_sample), SAMPLE_REMOTE, timeout=120)
    if remote.returncode != 0:
        raise RunnerError(f"adb push sample failed: {text_of(remote)}")
    data = local_sample.read_bytes()
    if use_root:
        uid = adb_text(serial, "shell", f"stat -c %u /data/data/{APP_ID}", timeout=30).strip()
        command = (
            f"su -c 'mkdir -p /data/data/{APP_ID}/cache && "
            f"cat {SAMPLE_REMOTE} > {APP_SAMPLE_PATH} && "
            f"chown {uid}:{uid} {APP_SAMPLE_PATH} && chmod 600 {APP_SAMPLE_PATH} && "
            f"restorecon {APP_SAMPLE_PATH}'"
        )
        output = adb_text(serial, "shell", command, timeout=60)
        verify = adb_text(serial, "shell", f"su -c 'sha256sum {APP_SAMPLE_PATH}'", timeout=30)
    else:
        result = run(
            ["adb", "-s", serial, "shell", f"run-as {APP_ID} sh -c 'cat > cache/{SAMPLE_NAME}'"],
            timeout=120,
            input_bytes=data,
        )
        if result.returncode != 0:
            raise RunnerError(
                "Could not deploy the synthetic sample without root or a debuggable app "
                f"(run-as failed): {text_of(result)}"
            )
        output = ""
        verify = adb_text(
            serial, "shell", f"run-as {APP_ID} sha256sum cache/{SAMPLE_NAME}", timeout=30
        )
    remote_hash = verify.split()[0] if verify.split() else ""
    local_hash = hashlib.sha256(data).hexdigest()
    if remote_hash != local_hash:
        raise RunnerError(
            f"Deployed sample hash mismatch: remote={remote_hash!r} local={local_hash!r} out={output}"
        )
    return local_hash


def wake_device(serial: str) -> None:
    adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=30)
    adb(serial, "shell", "wm", "dismiss-keyguard", timeout=30)


def build_apks(build_log: Path) -> None:
    gradlew = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    result = run(
        [str(gradlew), ":app:assembleRelease", ":benchmark:assembleBenchmark", "--console=plain"],
        timeout=2400,
    )
    build_log.write_bytes(result.stdout or b"")
    if result.returncode != 0:
        raise RunnerError(f"Gradle build failed ({result.returncode}); see {build_log}")


# ---------------------------------------------------------------------------------------------
# Measurement loop and report
# ---------------------------------------------------------------------------------------------
def metric_median(metrics: dict, name: str):
    metric = metrics.get(name)
    if not isinstance(metric, dict):
        return None
    if "median" in metric:
        return metric["median"]
    runs = metric.get("runs")
    if isinstance(runs, list) and runs and _is_number(runs[0]):
        return runs[0]
    return None


def shape_test_result(test: str, entry: dict | None, readings: dict | None, state: str) -> dict:
    metrics = entry.get("metrics", {}) if isinstance(entry, dict) else {}
    sampled = entry.get("sampledMetrics", {}) if isinstance(entry, dict) else {}
    result = {
        "state": state,
        "readablePageReached": readings.get("readablePageReached") if isinstance(readings, dict) else None,
        "probeSamples": readings.get("probeSamples") if isinstance(readings, dict) else None,
        "nonEmptySourceRangeCount": (
            readings.get("nonEmptySourceRangeCount") if isinstance(readings, dict) else None
        ),
        "minSourceChars": readings.get("minSourceChars") if isinstance(readings, dict) else None,
        "probeP50Ms": readings.get("p50Ms") if isinstance(readings, dict) else None,
        "probeP95Ms": readings.get("p95Ms") if isinstance(readings, dict) else None,
        "probeMaxMs": readings.get("maxMs") if isinstance(readings, dict) else None,
        "timeToInitialDisplayMsMedian": metric_median(metrics, "timeToInitialDisplayMs"),
        "frameCountMedian": metric_median(metrics, "frameCount"),
        "frameDurationCpuMsP50": sampled.get("frameDurationCpuMs", {}).get("P50")
        if isinstance(sampled.get("frameDurationCpuMs"), dict) else None,
        "frameDurationCpuMsP95": sampled.get("frameDurationCpuMs", {}).get("P95")
        if isinstance(sampled.get("frameDurationCpuMs"), dict) else None,
        "frameOverrunMsP50": sampled.get("frameOverrunMs", {}).get("P50")
        if isinstance(sampled.get("frameOverrunMs"), dict) else None,
        "frameOverrunMsP95": sampled.get("frameOverrunMs", {}).get("P95")
        if isinstance(sampled.get("frameOverrunMs"), dict) else None,
        "frameOverrunMsP99": sampled.get("frameOverrunMs", {}).get("P99")
        if isinstance(sampled.get("frameOverrunMs"), dict) else None,
        "touchToReadableTraceMs": metrics.get(TOUCH_TRACE_METRIC, {}).get("runs")
        if isinstance(metrics.get(TOUCH_TRACE_METRIC), dict) else None,
        "pageCommitCount": metrics.get(PAGE_COMMIT_METRIC, {}).get("runs")
        if isinstance(metrics.get(PAGE_COMMIT_METRIC), dict) else None,
    }
    return result


def render_summary(summary: dict) -> str:
    lines = [
        "# A06 v2 first-frame and page-turn benchmark run",
        "",
        f"- started: {summary['startedAt']}",
        f"- device: {summary['device']['model']} ({summary['device']['serial']}), "
        f"API {summary['device']['sdk']}, fingerprint `{summary['device']['fingerprint']}`",
        f"- app: `{APP_ID}` release-like, `{summary['app']['flags']}`",
        f"- benchmark APK: `{summary['apks']['benchmark']}`",
        f"- app APK sha256: `{summary['apks']['app']}`",
        "- compilation: `androidx.benchmark.compilation.enabled=false` "
        "(MIUI blocks the benchmark's shell reinstall; installed ART state is measured)",
        f"- sample: {summary['sample']['authorship']}, "
        f"bytes={summary['sample'].get('bytes')}, chars={summary['sample'].get('chars')}, "
        f"sha256 `{summary['sample']['sha256']}`",
        f"- requests: iterations={summary['args']['iterations']}, "
        f"turnIterations={summary['args']['turn_iterations']}, turns={summary['args']['turns']}",
        "",
        "| test | state | probe samples | P50 ms | P95 ms | max ms | TTID median ms | "
        "frame CPU P50/P95 ms | overrun P95/P99 ms | result |",
        "|---|---|---:|---:|---:|---:|---:|---|---|---|",
    ]
    for test in summary["order"]:
        row = summary["tests"].get(test, {})
        lines.append(
            f"| {test} | {row.get('state', '')} | {row.get('probeSamples')} | "
            f"{row.get('probeP50Ms')} | {row.get('probeP95Ms')} | {row.get('probeMaxMs')} | "
            f"{row.get('timeToInitialDisplayMsMedian')} | "
            f"{row.get('frameDurationCpuMsP50')}/{row.get('frameDurationCpuMsP95')} | "
            f"{row.get('frameOverrunMsP95')}/{row.get('frameOverrunMsP99')} | "
            f"{row.get('result')} |"
        )
    lines += [
        "",
        "Notes:",
        "- `probeP50/P95/max` are nearest-rank statistics of the probe's per-iteration wall clock; "
        "the probe rejects shelf/cover and loading placeholders and only stops on the A05 reader "
        "page semantics with non-empty text and a non-empty source range.",
        "- Probe timings for `coldImportToFirstReadablePage` include the v2 import on each cold "
        "launch. `firstInteractiveFrameIsMeasured` starts its own timer just before the shelf tap "
        "(touch→readable, including tap dispatch) and also records system "
        "`timeToInitialDisplayMs` for the cold launch to the shelf. "
        "`hotResumeFirstReadablePage` records the probe-only time after `am start -W` returns "
        "(the reader page is already present after resume); `startActivityAndWait` may include a "
        "fixed 2 s fallback sleep for already-running activities, so the hot launch latency is the "
        "system `timeToInitialDisplayMs` metric, not the probe total.",
        "- v2 has no persistent layout cache, so 'content present, no layout cache' means a cold "
        "process with the book already imported; the runner clears app data only before the "
        "cold-import scenario.",
        "- TTID ends at the first frame (no `reportFullyDrawn` is claimed); frame overrun/cpu "
        "metrics come from Perfetto via androidx.benchmark 1.5.0 `FrameTimingMetric`.",
        "- Iteration counts below the docs/02 section 4 suggestion (30 measured / 500 turns) are "
        "recorded in the requests line above; raise with `--iterations`/`--turns` for the full run.",
        "",
        "Audit errors: " + ("none" if not summary["errors"] else ""),
        *[f"- {e}" for e in summary["errors"]],
        "",
    ]
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--serial", default=None, help="adb serial (default: ANDROID_SERIAL / dc39c31d)")
    parser.add_argument("--build", action="store_true", help="build app release + benchmark APKs first")
    parser.add_argument("--skip-install", action="store_true")
    parser.add_argument("--iterations", type=int, default=30)
    parser.add_argument("--turn-iterations", type=int, default=1)
    parser.add_argument("--turns", type=int, default=500)
    parser.add_argument("--probe-timeout-ms", type=int, default=30_000)
    parser.add_argument("--tests", nargs="+", default=list(ALL_TESTS), choices=list(ALL_TESTS))
    parser.add_argument(
        "--sample-file",
        type=Path,
        default=None,
        help=(
            "Use a user-supplied local TXT instead of the self-authored synthetic sample. "
            "The file is pushed to the app's private cache for import and is NOT copied into "
            "the archive or logs; only its size and SHA-256 are recorded."
        ),
    )
    parser.add_argument("--archive", default=None)
    args = parser.parse_args()

    started = datetime.now(timezone.utc)
    archive = Path(args.archive) if args.archive else (
        ROOT / "build/acceptance" / f"{started.strftime('%Y%m%dT%H%M%SZ')}-benchmark-a06"
    )
    archive.mkdir(parents=True, exist_ok=True)
    errors: list[str] = []
    summary: dict = {}

    try:
        serial = choose_device(args.serial)
        info = device_info(serial)
        use_root = bool(info["rootAvailable"])
        if args.build:
            print("Building :app:assembleRelease + :benchmark:assembleBenchmark ...", flush=True)
            build_apks(archive / "build.log")
        if not args.skip_install:
            print(f"Installing release-like app and benchmark APK on {serial} ...", flush=True)
            install_apk(serial, APP_APK, use_root)
            install_apk(serial, BENCH_APK, use_root)
        flags = assert_release_like_target(serial)
        wake_device(serial)
        if args.sample_file is not None:
            local_sample = args.sample_file.resolve()
            if not local_sample.is_file():
                raise RunnerError(f"--sample-file does not exist: {local_sample}")
            sample_text = None
            sample_bytes = local_sample.read_bytes()
            if not sample_bytes:
                raise RunnerError("--sample-file is empty")
            sample_authorship = "local user-authorized book (not copied into archive)"
            sample_source_name = local_sample.name
        else:
            sample_text = build_sample_text()
            local_sample = archive / "synthetic-sample.txt"
            local_sample.write_text(sample_text, encoding="utf-8")
            sample_bytes = local_sample.read_bytes()
            sample_authorship = "self-authored"
            sample_source_name = local_sample.name
        sample_hash = deploy_sample(serial, local_sample, use_root)

        summary = {
            "startedAt": started.isoformat(),
            "device": info,
            "app": {"package": APP_ID, "flags": flags, "profileable": True},
            "apks": {
                "app": sha256_file(APP_APK) if APP_APK.is_file() else None,
                "benchmark": sha256_file(BENCH_APK) if BENCH_APK.is_file() else None,
            },
            "sample": {
                "sha256": sample_hash,
                "bytes": len(sample_bytes),
                "chars": len(sample_text) if sample_text is not None else None,
                "authorship": sample_authorship,
                "sourceName": sample_source_name,
            },
            "args": {
                "iterations": args.iterations,
                "turn_iterations": args.turn_iterations,
                "turns": args.turns,
                "probe_timeout_ms": args.probe_timeout_ms,
                "tests": args.tests,
            },
            "benchmarkArgs": BENCHMARK_ARGS,
            "order": args.tests,
            "tests": {},
            "errors": errors,
        }

        for test in args.tests:
            print(f"Running {test} ...", flush=True)
            # Detect a concurrent debug reinstall before spending time on the test.
            flags = assert_release_like_target(serial)
            summary["app"]["flags"] = flags
            # Isolate every scenario. The cold-import scenario intentionally imports the
            # sample on each of its N iterations; without clearing between scenarios, a
            # large real book would leave N copies in the library and make later setup
            # (hot resume / page turns) import-heavy and slow.
            adb(serial, "shell", "pm", "clear", APP_ID, timeout=60)
            sample_hash = deploy_sample(serial, local_sample, use_root)
            summary["sample"]["sha256"] = sample_hash
            adb(serial, "shell", "am", "force-stop", APP_ID, timeout=60)
            wake_device(serial)

            instrument_args = {
                "class": f"{TEST_CLASS}#{test}",
                "shuli.iterations": args.iterations,
                "shuli.turnIterations": args.turn_iterations,
                "shuli.turnsPerIteration": args.turns,
                "shuli.probeTimeoutMs": args.probe_timeout_ms,
                **BENCHMARK_ARGS,
            }
            command = ["adb", "-s", serial, "shell", "am", "instrument", "-w", "-r"]
            for key, value in instrument_args.items():
                command += ["-e", key, str(value)]
            command.append(RUNNER)
            try:
                result = run(command, timeout= max(600, args.turns * 3 + 600))
            except subprocess.TimeoutExpired:
                errors.append(f"{test}: instrumentation timed out")
                summary["tests"][test] = {"state": "", "result": "timeout"}
                continue
            output = text_of(result)
            (archive / f"{test}.instrumentation.log").write_text(output, encoding="utf-8")
            errors.extend(f"{test}: {e}" for e in audit_instrumentation_output(output, test))

            pulled_bench = archive / f"{test}.benchmarkData.json"
            pulled_readings = archive / f"{test}.readings.json"
            bench_data = None
            readings = None
            pull = adb(serial, "pull", BENCH_DATA_REMOTE, str(pulled_bench), timeout=120)
            if pull.returncode == 0 and pulled_bench.is_file():
                try:
                    bench_data = json.loads(pulled_bench.read_text(encoding="utf-8"))
                except json.JSONDecodeError as exc:
                    errors.append(f"{test}: benchmarkData.json is not valid JSON: {exc}")
            else:
                errors.append(f"{test}: benchmarkData.json was not produced ({text_of(pull)[-300:]})")
            readings_remote = f"{READINGS_DIR}/shuli-a06-{test}.json"
            if test != PAGE_TURN_TEST:
                pull = adb(serial, "pull", readings_remote, str(pulled_readings), timeout=120)
                if pull.returncode == 0 and pulled_readings.is_file():
                    try:
                        readings = json.loads(pulled_readings.read_text(encoding="utf-8"))
                    except json.JSONDecodeError as exc:
                        errors.append(f"{test}: readings JSON is not valid JSON: {exc}")
                else:
                    errors.append(f"{test}: probe readings JSON was not produced")
            else:
                pull = adb(serial, "pull", readings_remote, str(pulled_readings), timeout=120)
                if pull.returncode == 0 and pulled_readings.is_file():
                    readings = json.loads(pulled_readings.read_text(encoding="utf-8"))

            iterations_for_test = args.turn_iterations if test == PAGE_TURN_TEST else args.iterations
            if bench_data is not None:
                errors.extend(
                    f"{test}: {e}" for e in audit_benchmark_data(
                        bench_data,
                        test,
                        iterations=iterations_for_test,
                        turns=args.turns if test == PAGE_TURN_TEST else None,
                    )
                )
            if test in PROBE_TESTS or readings is not None:
                errors.extend(
                    f"{test}: {e}" for e in audit_readings(readings, test, iterations=iterations_for_test)
                )
            state = readings.get("state", "") if isinstance(readings, dict) else ""
            entry = _benchmark_entry(bench_data, test) if isinstance(bench_data, dict) else None
            row = shape_test_result(test, entry, readings, state)
            row["result"] = "pending audit"
            summary["tests"][test] = row

        if args.sample_file is None:
            errors.extend(audit_privacy(archive, synthetic_sentences_for_privacy_audit()))
        for test, row in summary["tests"].items():
            row["result"] = "audited" if not any(e.startswith(f"{test}:") for e in errors) else "audit failed"

        summary["errors"] = errors
        summary["finishedAt"] = datetime.now(timezone.utc).isoformat()
        (archive / "summary.json").write_text(
            json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        (archive / "SUMMARY.md").write_text(render_summary(summary), encoding="utf-8")
        print(f"ARCHIVE: {archive}", flush=True)
        if errors:
            (archive / "error.txt").write_text("\n".join(errors) + "\n", encoding="utf-8")
            print("A06 BENCHMARK AUDIT FAILED:", flush=True)
            for error in errors:
                print(f"  - {error}", flush=True)
            return 1
        print("A06 BENCHMARK AUDIT PASSED", flush=True)
        print((archive / "SUMMARY.md").read_text(encoding="utf-8"), flush=True)
        return 0
    except (RunnerError, subprocess.TimeoutExpired) as exc:
        errors.append(str(exc))
        if summary:
            summary["errors"] = errors
            summary.setdefault("finishedAt", datetime.now(timezone.utc).isoformat())
            (archive / "summary.json").write_text(
                json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
            )
        (archive / "error.txt").write_text("\n".join(errors) + "\n", encoding="utf-8")
        print(f"A06 BENCHMARK RUNNER FAILED: {exc}", flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
