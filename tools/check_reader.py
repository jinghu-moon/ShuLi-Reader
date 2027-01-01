"""Local/CI checks for the reader. No private book is needed.

The runner and the report auditor are deliberately separate.  A Gradle exit code,
an empty XML folder, a stale report, skipped target methods or a benchmark that
returned early can therefore never be interpreted as a passing acceptance run.
"""
import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from urllib.parse import unquote, urlsplit
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ACCEPTANCE = "reader.layout.ReaderUpgradeAcceptanceTest"
NOVEL = "reader.layout.NovelInputTest"
BENCH = "reader.layout.PerfBenchmarkTest"
ACCEPTANCE_METHODS = (
    "oneHeading30k",
    "oneHeading500k",
    "oneHeading2m",
    "numberAndChapterUnitCanBeSeparatedByWhitespace",
    "consecutiveHeadingsWithEquivalentSubtitlesDoNotCreateAnEmptyChapter",
    "explicitSectioningWorksWithinAnUnpunctuatedParagraph",
    "patternMatchingOnlyHeadingPrefixPreviewsTheSameTitlesAsApplied",
    "importRetainsTheJoinerInsideAnEmoji",
)
FIXTURE_FILES = (
    "single_chapter_30k_chars.txt",
    "single_chapter_500k_chars.txt",
    "single_chapter_2m_chars.txt",
    "single_chapter_500k_single_paragraph.txt",
    "single_chapter_13m_chars_utf8_39mb.txt",
    "single_chapter_18_7m_chars_gb18030.txt",
    "no_toc_60k_single_paragraph.txt",
    "three_chapters_500k_middle.txt",
)
LINK = re.compile(r"!?\[[^\]\n]*\]\((<[^>]+>|[^)\s]+)(?:\s+\"[^\"]+\")?\)")
FIXTURE_LINE = re.compile(r"^\[FIXTURE\]\s+(\S+)\s+headings=\d+\s+marks=\d+\s+chars=\d+$")
BENCH_SOURCE = re.compile(r"^\[BENCH\]\s+source=\S+.*size=\d+ bytes$", re.MULTILINE)
BENCH_CHAPTERS = re.compile(r"^\[BENCH\]\s+chapters=\d+\s+totalChars=\d+\s+slbBytes=\d+$", re.MULTILINE)
BENCH_PAGES = re.compile(r"^\[BENCH\]\s+totalPages=\d+$", re.MULTILINE)


class ReportAuditError(RuntimeError):
    """The on-disk reports do not prove that the requested checks ran."""


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def check_links() -> None:
    count = 0
    missing = []
    for doc in (ROOT / "docs").rglob("*.md"):
        fence = False
        for number, line in enumerate(doc.read_text(encoding="utf-8").splitlines(), 1):
            if line.lstrip().startswith(("~~~", "```")):
                fence = not fence
                continue
            if fence:
                continue
            for match in LINK.finditer(line):
                target = urlsplit(match.group(1).strip("<>"))
                if target.scheme or target.netloc or not target.path:
                    continue
                count += 1
                path = doc.parent / unquote(target.path)
                if not path.exists():
                    missing.append(f"{doc.name}:{number} {target.path}")
    if missing:
        raise SystemExit("Broken local links:\n" + "\n".join(missing))
    print(f"docs: {count} local links OK", flush=True)


def _parse_timestamp(value: str) -> datetime:
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).astimezone(timezone.utc)
    except ValueError as exc:
        raise ReportAuditError(f"Invalid JUnit timestamp: {value!r}") from exc


def _load_reports(folder: Path):
    xml_files = sorted(folder.glob("TEST-*.xml"))
    if not xml_files:
        raise ReportAuditError(f"No JUnit reports found in {folder}")
    cases = []
    suite_times = []
    output_parts = []
    for xml in xml_files:
        try:
            root = ET.parse(xml).getroot()
        except ET.ParseError as exc:
            raise ReportAuditError(f"Malformed report {xml.name}: {exc}") from exc
        if root.tag != "testsuite":
            raise ReportAuditError(f"Unexpected report root in {xml.name}: {root.tag}")
        stamp = root.get("timestamp")
        if not stamp:
            raise ReportAuditError(f"Missing timestamp in {xml.name}")
        suite_times.append((xml.name, _parse_timestamp(stamp)))
        output_parts.extend((node.text or "") for node in root.iter("system-out"))
        for case in root.iter("testcase"):
            if case.find("error") is not None:
                status = "error"
            elif case.find("failure") is not None:
                status = "failure"
            elif case.find("skipped") is not None:
                status = "skipped"
            else:
                status = "passed"
            cases.append({
                "classname": case.get("classname", ""),
                "name": case.get("name", ""),
                "status": status,
            })
    if not cases:
        raise ReportAuditError(f"Reports in {folder} contain no test cases")
    return cases, suite_times, "\n".join(output_parts)


def _fixture_names(output: str) -> set[str]:
    names = set()
    verified = None
    for line in output.splitlines():
        match = FIXTURE_LINE.match(line.strip())
        if match:
            names.add(match.group(1))
        if line.strip().startswith("[FIXTURE] verified="):
            try:
                verified = int(line.strip().split("=", 1)[1])
            except ValueError:
                verified = -1
    expected = set(FIXTURE_FILES)
    missing = sorted(expected - names)
    if missing:
        raise ReportAuditError("Missing fixture execution records: " + ", ".join(missing))
    if verified != len(FIXTURE_FILES):
        raise ReportAuditError(
            f"Fixture verification record incomplete: expected {len(FIXTURE_FILES)}, got {verified}"
        )
    return names


def audit_results(
    folder: Path,
    strict: bool,
    *,
    started_at: datetime | None = None,
    require_fixtures: bool = True,
    require_bench: bool = False,
) -> dict:
    """Audit Gradle JUnit XML reports and return a small evidence summary."""
    cases, suite_times, output = _load_reports(folder)
    if started_at is not None:
        threshold = started_at - timedelta(seconds=5)
        stale = [f"{name} @ {stamp.isoformat()}" for name, stamp in suite_times if stamp < threshold]
        if stale:
            raise ReportAuditError("Stale report(s) predate this run: " + "; ".join(stale))

    acceptance_cases = [case for case in cases if case["classname"] == ACCEPTANCE]
    selected_names = {case["name"] for case in acceptance_cases}
    missing = sorted(set(ACCEPTANCE_METHODS) - selected_names)
    if missing:
        raise ReportAuditError("Missing acceptance methods: " + ", ".join(missing))

    failures = [case for case in cases if case["status"] in ("failure", "error")]
    if failures:
        names = ", ".join(f"{case['classname']}.{case['name']}" for case in failures[:12])
        raise ReportAuditError(f"JVM suite contains {len(failures)} failing/error test(s): {names}")

    skipped = [case for case in cases if case["status"] == "skipped"]
    unexpected = [case for case in skipped if case["classname"] != ACCEPTANCE]
    if unexpected:
        names = ", ".join(f"{case['classname']}.{case['name']}" for case in unexpected[:12])
        raise ReportAuditError("Unexpected skipped tests: " + names)
    if strict and skipped:
        raise ReportAuditError(f"Strict run cannot skip tests; found {len(skipped)} skipped acceptance method(s)")

    if require_fixtures:
        fixture_case = next(
            (case for case in cases
             if case["classname"] == NOVEL and case["name"] == "giantParagraphsAndLongNovel"),
            None,
        )
        if fixture_case is None:
            raise ReportAuditError("Missing novel fixture suite method giantParagraphsAndLongNovel")
        if fixture_case["status"] != "passed":
            raise ReportAuditError("Novel fixture suite did not pass")
        _fixture_names(output)

    benchmark_verified = False
    if require_bench:
        bench_case = next(
            (case for case in cases
             if case["classname"] == BENCH and case["name"] == "benchmarkRealNovelPipeline"),
            None,
        )
        if bench_case is None or bench_case["status"] != "passed":
            raise ReportAuditError("Real-book benchmark method did not run and pass")
        if not (BENCH_SOURCE.search(output) and BENCH_CHAPTERS.search(output) and BENCH_PAGES.search(output)):
            raise ReportAuditError(
                "The real-book benchmark returned early or produced no [BENCH] source/chapters/pages record"
            )
        benchmark_verified = True

    summary = {
        "total": len(cases),
        "acceptance": len(acceptance_cases),
        "skipped": len(skipped),
        "failed": len(failures),
        "strict": strict,
        "fixtures": len(FIXTURE_FILES) if require_fixtures else 0,
        "benchmark": benchmark_verified,
    }
    print(
        f"JVM: {summary['total']} tests, {summary['acceptance']} acceptance, "
        f"{summary['skipped']} skipped, {summary['failed']} failed",
        flush=True,
    )
    return summary


def check_results(folder, strict):
    """Backward-compatible wrapper used by older shell snippets."""
    audit_results(folder, strict)


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(1 << 20):
            digest.update(chunk)
    return digest.hexdigest().upper()


def _git(*args: str) -> str:
    result = subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True)
    return result.stdout.strip() if result.returncode == 0 else ""


def _run_gradle(wrapper: Path, env: dict, log_path: Path) -> int:
    process = subprocess.Popen(
        [str(wrapper), ":app:testDebugUnitTest", "--rerun", "--console=plain"],
        cwd=ROOT,
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    with log_path.open("w", encoding="utf-8") as log:
        assert process.stdout is not None
        for line in process.stdout:
            sys.stdout.write(line)
            sys.stdout.flush()
            log.write(line)
        return process.wait()


def run_checks(strict: bool, bench: bool) -> int:
    started_at = utc_now()
    mode = "v3" if strict else "normal"
    archive = ROOT / "build" / "acceptance" / f"{started_at.strftime('%Y%m%dT%H%M%SZ')}-{mode}"
    archive.mkdir(parents=True, exist_ok=True)
    python = [sys.executable, "-B"]
    subprocess.run(python + ["-m", "unittest", "discover", "-s", "tools"], cwd=ROOT, check=True)

    results_dir = ROOT / "app/build/test-results/testDebugUnitTest"
    if results_dir.exists():
        shutil.rmtree(results_dir)
    metadata = {
        "mode": mode,
        "strict": strict,
        "benchmarkRequested": bench,
        "startedAt": started_at.isoformat(),
        "head": _git("rev-parse", "HEAD"),
        "workingTree": _git("status", "--short"),
        "archive": str(archive),
    }
    with tempfile.TemporaryDirectory() as tmp:
        generator = python + ["tools/generate_large_chapter_fixtures.py", "--out-dir", tmp]
        subprocess.run(generator, cwd=ROOT, check=True)
        subprocess.run(generator + ["--verify"], cwd=ROOT, check=True)
        manifest = Path(tmp) / "manifest.json"
        metadata["fixtureManifestSha256"] = _sha256(manifest)
        metadata["fixtureInputs"] = {
            name: _sha256(Path(tmp) / name) for name in FIXTURE_FILES
        }
        if bench:
            source = Path(os.getenv("SHULI_BENCH_FILE") or
                          ROOT / "benchmark-fixtures/校花的贴身高手_鱼人二代.txt")
            if source.is_file():
                metadata["realBook"] = {"name": source.name, "bytes": source.stat().st_size,
                                        "sha256": _sha256(source)}
            else:
                metadata["realBook"] = {"name": source.name, "missing": True}

        env = dict(os.environ, SHULI_FIXTURE_DIR=tmp, SHULI_VERIFY_READER_V3=str(strict).lower())
        wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        code = _run_gradle(wrapper, env, archive / "gradle.log")
        metadata["gradleExit"] = code
        if results_dir.exists():
            for xml in results_dir.glob("TEST-*.xml"):
                shutil.copy2(xml, archive / xml.name)
        try:
            summary = audit_results(
                results_dir,
                strict,
                started_at=started_at,
                require_bench=bench,
            )
            metadata["audit"] = summary
        except ReportAuditError as exc:
            metadata["auditError"] = str(exc)
            (archive / "metadata.json").write_text(
                json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
            )
            print(f"AUDIT FAILED: {exc}", flush=True)
            print(f"Report archive: {archive}", flush=True)
            return 1
        (archive / "metadata.json").write_text(
            json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        print(f"Report archive: {archive}", flush=True)
        if code:
            print(f"Gradle failed with exit code {code} even though the report audit passed", flush=True)
            return code
        return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--docs-only", action="store_true")
    mode.add_argument("--v3", action="store_true")
    args = parser.parse_args()
    check_links()
    if args.docs_only:
        return 0
    strict = args.v3 or os.getenv("SHULI_VERIFY_READER_V3") == "true"
    bench = os.getenv("SHULI_BENCH") == "true"
    return run_checks(strict, bench)


if __name__ == "__main__":
    raise SystemExit(main())
