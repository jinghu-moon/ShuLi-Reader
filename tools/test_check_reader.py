"""Regression tests for the acceptance report auditor (A01)."""
from __future__ import annotations

from datetime import datetime, timedelta, timezone
from pathlib import Path
from tempfile import TemporaryDirectory
import sys
import unittest
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parent))

import check_reader


ACCEPTANCE_CLASS = "reader.layout.ReaderUpgradeAcceptanceTest"
NOVEL_CLASS = "reader.layout.NovelInputTest"
BENCH_CLASS = "reader.layout.PerfBenchmarkTest"
NOW = datetime(2027, 1, 1, 12, 0, 0, tzinfo=timezone.utc)


def stamp(when: datetime) -> str:
    return when.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.") + f"{when.microsecond // 1000:03d}Z"


def fixture_output(names: list[str]) -> str:
    lines = [f"[FIXTURE] {name} headings=1 marks=3 chars=100" for name in names]
    lines.append(f"[FIXTURE] verified={len(names)}")
    return "\n".join(lines)


def bench_output() -> str:
    return "\n".join(
        [
            "[BENCH] source=校花的贴身高手_鱼人二代.txt size=85528917 bytes",
            "[BENCH]    chapters=13852 totalChars=27911832 slbBytes=56397838",
            "[BENCH]    headings=13849 nonHeading=3",
            "[BENCH]    totalPages=114256",
        ]
    )


def write_suite(
    folder: Path,
    classname: str,
    cases: list[tuple[str, str]],
    *,
    timestamp: datetime | None = None,
    output: str = "",
    failure_message: str = "expected:<1> but was:<0>",
) -> None:
    """Write a Gradle-shaped JUnit XML report.

    ``cases`` is a list of ``(method, status)`` with status in pass/skip/fail/error.
    """
    when = timestamp or NOW
    skipped = sum(1 for _, status in cases if status == "skip")
    failures = sum(1 for _, status in cases if status == "fail")
    errors = sum(1 for _, status in cases if status == "error")
    rows = []
    for name, status in cases:
        attrs = f'name="{escape(name)}" classname="{escape(classname)}" time="0.001"'
        if status == "pass":
            rows.append(f"  <testcase {attrs}/>")
        elif status == "skip":
            rows.append(f'  <testcase {attrs}><skipped message="fixture"/></testcase>')
        else:
            tag = "failure" if status == "fail" else "error"
            rows.append(
                f'  <testcase {attrs}><{tag} message="{escape(failure_message)}" '
                f'type="java.lang.AssertionError">{escape(failure_message)}</{tag}></testcase>'
            )
    xml = "\n".join(
        [
            '<?xml version="1.0" encoding="UTF-8"?>',
            f'<testsuite name="{escape(classname)}" tests="{len(cases)}" skipped="{skipped}" '
            f'failures="{failures}" errors="{errors}" timestamp="{stamp(when)}" hostname="test" time="0.01">',
            "  <properties/>",
            *rows,
            f"  <system-out><![CDATA[{output}]]></system-out>",
            "  <system-err><![CDATA[]]></system-err>",
            "</testsuite>",
        ]
    )
    (folder / f"TEST-{classname}.xml").write_text(xml, encoding="utf-8")


def passing_acceptance(status: str = "pass") -> list[tuple[str, str]]:
    return [(name, status) for name in sorted(check_reader.ACCEPTANCE_METHODS)]


def valid_reports(folder: Path, acceptance_status: str = "pass", *, with_bench: bool = False) -> None:
    write_suite(folder, ACCEPTANCE_CLASS, passing_acceptance(acceptance_status))
    write_suite(
        folder,
        NOVEL_CLASS,
        [("giantParagraphsAndLongNovel", "pass"), ("splitCrLfAndSupplementaryCharacter", "pass")],
        output=fixture_output(check_reader.FIXTURE_FILES),
    )
    write_suite(
        folder,
        BENCH_CLASS,
        [("benchmarkRealNovelPipeline", "pass")],
        output=bench_output() if with_bench else "",
    )


class ReportAuditTest(unittest.TestCase):
    def test_normal_baseline_requires_all_eight_methods_and_fixture_records(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder, acceptance_status="skip")
            result = check_reader.audit_results(folder, strict=False, started_at=NOW)
            self.assertEqual(8, result["acceptance"])
            self.assertGreaterEqual(result["total"], 11)
            self.assertEqual(8, result["skipped"])

    def test_empty_folder_is_not_success(self) -> None:
        with TemporaryDirectory() as tmp:
            with self.assertRaises(check_reader.ReportAuditError):
                check_reader.audit_results(Path(tmp), strict=False, started_at=NOW)

    def test_report_with_zero_cases_is_not_success(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            write_suite(folder, "reader.layout.EmptyTest", [], timestamp=NOW)
            with self.assertRaises(check_reader.ReportAuditError):
                check_reader.audit_results(folder, strict=False)

    def test_missing_acceptance_method_is_rejected(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder)
            write_suite(folder, ACCEPTANCE_CLASS, passing_acceptance()[:-1])
            with self.assertRaisesRegex(check_reader.ReportAuditError, "Missing acceptance methods"):
                check_reader.audit_results(folder, strict=False)

    def test_any_skipped_non_acceptance_test_is_rejected(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder)
            write_suite(
                folder,
                NOVEL_CLASS,
                [("giantParagraphsAndLongNovel", "skip")],
                output=fixture_output(check_reader.FIXTURE_FILES),
            )
            with self.assertRaisesRegex(check_reader.ReportAuditError, "Unexpected skipped"):
                check_reader.audit_results(folder, strict=False)

    def test_strict_rejects_skipped_acceptance_tests(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder, acceptance_status="skip")
            with self.assertRaisesRegex(check_reader.ReportAuditError, "Strict run cannot skip"):
                check_reader.audit_results(folder, strict=True)

    def test_strict_accepts_all_passing_reports_with_fixtures_and_benchmark(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder, with_bench=True)
            result = check_reader.audit_results(
                folder, strict=True, started_at=NOW, require_bench=True
            )
            self.assertEqual(0, result["skipped"])
            self.assertEqual(0, result["failed"])
            self.assertTrue(result["benchmark"])

    def test_failed_or_error_case_is_never_success(self) -> None:
        for status in ("fail", "error"):
            with self.subTest(status=status), TemporaryDirectory() as tmp:
                folder = Path(tmp)
                valid_reports(folder)
                write_suite(folder, "reader.layout.OtherTest", [("broken", status)])
                with self.assertRaisesRegex(check_reader.ReportAuditError, "failing"):
                    check_reader.audit_results(folder, strict=False)

    def test_missing_fixture_execution_record_is_rejected(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder)
            names = check_reader.FIXTURE_FILES[:-1]
            write_suite(
                folder,
                NOVEL_CLASS,
                [("giantParagraphsAndLongNovel", "pass")],
                output=fixture_output(names),
            )
            with self.assertRaisesRegex(check_reader.ReportAuditError, "Missing fixture"):
                check_reader.audit_results(folder, strict=False)

    def test_stale_report_is_rejected(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder)
            old = NOW - timedelta(minutes=30)
            write_suite(folder, ACCEPTANCE_CLASS, passing_acceptance(), timestamp=old)
            with self.assertRaisesRegex(check_reader.ReportAuditError, "Stale report"):
                check_reader.audit_results(folder, strict=True, started_at=NOW)

    def test_benchmark_early_return_is_not_a_real_book_result(self) -> None:
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            valid_reports(folder, with_bench=False)
            with self.assertRaisesRegex(check_reader.ReportAuditError, "real-book benchmark"):
                check_reader.audit_results(folder, strict=True, require_bench=True)

    def test_clean_environment_checks(self) -> None:
        self.assertEqual(8, len(check_reader.FIXTURE_FILES))
        self.assertEqual(8, len(check_reader.ACCEPTANCE_METHODS))


if __name__ == "__main__":
    unittest.main()
