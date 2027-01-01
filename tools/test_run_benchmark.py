"""Unit tests for the A06 benchmark runner's report audits (no device required)."""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_benchmark as rb  # noqa: E402

PROBE_TESTS = (
    "coldImportToFirstReadablePage",
    "firstInteractiveFrameIsMeasured",
    "hotResumeFirstReadablePage",
)


class ReadingsAuditTest(unittest.TestCase):
    def readings(self, test: str, iterations: int = 3) -> dict:
        return {
            "test": test,
            "targetPackage": "com.shuli.reader",
            "iterations": iterations,
            "probeSamples": iterations,
            "readablePageReached": True,
            "nonEmptySourceRangeCount": iterations,
            "minSourceChars": 48,
            "readingsMs": [100.0, 110.0, 120.0][:iterations],
        }

    def test_valid_probe_readings_pass(self) -> None:
        for test in PROBE_TESTS:
            with self.subTest(test=test):
                self.assertEqual([], rb.audit_readings(self.readings(test), test, iterations=3))

    def test_placeholder_only_report_is_rejected(self) -> None:
        # A reader that never commits a page reports no probe samples and readablePageReached false.
        data = self.readings("firstInteractiveFrameIsMeasured", 3)
        data.update(readablePageReached=False, probeSamples=0, nonEmptySourceRangeCount=0,
                    minSourceChars=None, readingsMs=[])
        errors = rb.audit_readings(data, "firstInteractiveFrameIsMeasured", iterations=3)
        self.assertTrue(any("readablePageReached" in e for e in errors), errors)
        self.assertTrue(any("probeSamples" in e for e in errors), errors)

    def test_missing_probe_samples_are_rejected(self) -> None:
        data = self.readings("firstInteractiveFrameIsMeasured", 2)
        errors = rb.audit_readings(data, "firstInteractiveFrameIsMeasured", iterations=3)
        self.assertTrue(any("probeSamples" in e for e in errors), errors)

    def test_empty_source_range_is_rejected(self) -> None:
        data = self.readings("firstInteractiveFrameIsMeasured")
        data["nonEmptySourceRangeCount"] = 2
        errors = rb.audit_readings(data, "firstInteractiveFrameIsMeasured", iterations=3)
        self.assertTrue(any("nonEmptySourceRangeCount" in e for e in errors), errors)

        data = self.readings("firstInteractiveFrameIsMeasured")
        data["minSourceChars"] = 0
        errors = rb.audit_readings(data, "firstInteractiveFrameIsMeasured", iterations=3)
        self.assertTrue(any("minSourceChars" in e for e in errors), errors)

    def test_missing_or_foreign_readings_are_rejected(self) -> None:
        self.assertTrue(rb.audit_readings(None, "firstInteractiveFrameIsMeasured", iterations=3))
        data = self.readings("hotResumeFirstReadablePage")
        errors = rb.audit_readings(data, "firstInteractiveFrameIsMeasured", iterations=3)
        self.assertTrue(any("test" in e for e in errors), errors)

    def test_reading_values_must_be_finite_positive(self) -> None:
        data = self.readings("hotResumeFirstReadablePage")
        data["readingsMs"] = [100.0, "oops", -1.0]
        self.assertTrue(rb.audit_readings(data, "hotResumeFirstReadablePage", iterations=3))

    def test_page_turn_readings_need_no_probe_samples(self) -> None:
        data = {
            "test": "pageTurnFrameTimingBaseline",
            "targetPackage": "com.shuli.reader",
            "iterations": 1,
            "probeSamples": 0,
            "readablePageReached": True,
            "nonEmptySourceRangeCount": 0,
            "minSourceChars": None,
            "readingsMs": [],
        }
        self.assertEqual([], rb.audit_readings(data, "pageTurnFrameTimingBaseline", iterations=1))
        data["readablePageReached"] = False
        self.assertTrue(rb.audit_readings(data, "pageTurnFrameTimingBaseline", iterations=1))


class BenchmarkDataAuditTest(unittest.TestCase):
    def data(self, test: str, iterations: int = 3) -> dict:
        metrics = {
            "frameCount": {"minimum": 120.0, "maximum": 120.0, "median": 120.0,
                           "runs": [120.0] * iterations},
        }
        sampled = {
            "frameDurationCpuMs": {"P50": 2.0, "P90": 3.0, "P95": 4.0, "P99": 8.0,
                                   "runs": [[2.0, 3.0]] * iterations},
            "frameOverrunMs": {"P50": -8.0, "P90": -2.0, "P95": 1.0, "P99": 30.0,
                               "runs": [[-8.0, 1.0]] * iterations},
        }
        if test in PROBE_TESTS:
            metrics["timeToInitialDisplayMs"] = {
                "minimum": 500.0, "maximum": 600.0, "median": 550.0, "runs": [500.0, 600.0, 550.0],
            }
        if test == "firstInteractiveFrameIsMeasured":
            metrics["ShuliReader.Bench.TouchToReadableFirstMs"] = {"runs": [150.0, 170.0, 160.0]}
        if test == "pageTurnFrameTimingBaseline":
            metrics["ShuliReader.Reader.PageCommitCount"] = {"runs": [49.0] * iterations}
        return {
            "context": {"build": {"model": "M2012K11AC", "sdk": 33}},
            "benchmarks": [{"name": test, "className": "x", "metrics": metrics,
                            "sampledMetrics": sampled}],
        }

    def test_valid_probe_benchmark_data_passes(self) -> None:
        for test in PROBE_TESTS:
            with self.subTest(test=test):
                self.assertEqual([], rb.audit_benchmark_data(self.data(test), test, iterations=3))

    def test_missing_startup_metric_is_rejected(self) -> None:
        data = self.data("coldImportToFirstReadablePage")
        del data["benchmarks"][0]["metrics"]["timeToInitialDisplayMs"]
        errors = rb.audit_benchmark_data(data, "coldImportToFirstReadablePage", iterations=3)
        self.assertTrue(any("timeToInitialDisplayMs" in e for e in errors), errors)

    def test_frames_are_required(self) -> None:
        data = self.data("hotResumeFirstReadablePage")
        del data["benchmarks"][0]["metrics"]["frameCount"]
        errors = rb.audit_benchmark_data(data, "hotResumeFirstReadablePage", iterations=3)
        self.assertTrue(any("frameCount" in e for e in errors), errors)

    def test_missing_test_entry_is_rejected(self) -> None:
        data = self.data("coldImportToFirstReadablePage")
        data["benchmarks"][0]["name"] = "someOtherTest"
        errors = rb.audit_benchmark_data(data, "coldImportToFirstReadablePage", iterations=3)
        self.assertTrue(any("benchmark entry" in e for e in errors), errors)

    def test_touch_to_readable_trace_metric_required(self) -> None:
        data = self.data("firstInteractiveFrameIsMeasured")
        del data["benchmarks"][0]["metrics"]["ShuliReader.Bench.TouchToReadableFirstMs"]
        errors = rb.audit_benchmark_data(data, "firstInteractiveFrameIsMeasured", iterations=3)
        self.assertTrue(any("TouchToReadable" in e for e in errors), errors)

    def test_page_turn_requires_page_commit_count(self) -> None:
        data = self.data("pageTurnFrameTimingBaseline", iterations=1)
        self.assertEqual([], rb.audit_benchmark_data(data, "pageTurnFrameTimingBaseline", iterations=1))
        data["benchmarks"][0]["metrics"]["ShuliReader.Reader.PageCommitCount"] = {"runs": [0.0]}
        errors = rb.audit_benchmark_data(data, "pageTurnFrameTimingBaseline", iterations=1)
        self.assertTrue(any("PageCommitCount" in e for e in errors), errors)

    def test_page_turn_requires_every_requested_commit(self) -> None:
        data = self.data("pageTurnFrameTimingBaseline", iterations=1)
        self.assertEqual(
            [],
            rb.audit_benchmark_data(
                data, "pageTurnFrameTimingBaseline", iterations=1, turns=49
            ),
        )
        errors = rb.audit_benchmark_data(
            data, "pageTurnFrameTimingBaseline", iterations=1, turns=500
        )
        self.assertTrue(any("committed 49 pages" in e for e in errors), errors)


class InstrumentationAuditTest(unittest.TestCase):
    def test_ok_output_passes(self) -> None:
        output = (
            "INSTRUMENTATION_STATUS: class=com.shuli.reader.benchmark.ReaderStartupBenchmarkTest\n"
            "INSTRUMENTATION_STATUS: test=firstInteractiveFrameIsMeasured\n"
            "INSTRUMENTATION_STATUS_CODE: 0\n"
            "Time: 20.0\n\nOK (1 test)\n\nINSTRUMENTATION_CODE: -1\n"
        )
        self.assertEqual([], rb.audit_instrumentation_output(output, "firstInteractiveFrameIsMeasured"))

    def test_failed_or_empty_output_is_rejected(self) -> None:
        self.assertTrue(rb.audit_instrumentation_output("", "firstInteractiveFrameIsMeasured"))
        bad = "FAILURES!!!\nTests run: 1,  Failures: 1\n1) firstInteractiveFrameIsMeasured\n"
        self.assertTrue(rb.audit_instrumentation_output(bad, "firstInteractiveFrameIsMeasured"))
        timeout = "com.shuli.reader.benchmark.ReadableFrameTimeout: Reader did not expose a readable page\n"
        self.assertTrue(rb.audit_instrumentation_output(timeout, "firstInteractiveFrameIsMeasured"))

    def test_wrong_test_name_is_rejected(self) -> None:
        output = "INSTRUMENTATION_STATUS: test=someOtherTest\nOK (1 test)\n"
        self.assertTrue(rb.audit_instrumentation_output(output, "firstInteractiveFrameIsMeasured"))


class PrivacyAuditTest(unittest.TestCase):
    SENTENCE = "江水平静，船灯初上，远处的钟声掠过河面。"

    def test_numeric_report_without_synthetic_body_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            Path(tmp, "readings.json").write_text(json.dumps({"readingsMs": [1.0, 2.0]}), encoding="utf-8")
            self.assertEqual([], rb.audit_privacy(Path(tmp), [self.SENTENCE]))

    def test_synthetic_body_leak_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            Path(tmp, "instrumentation.log").write_text(
                "some log line " + self.SENTENCE + " more", encoding="utf-8")
            errors = rb.audit_privacy(Path(tmp), [self.SENTENCE])
            self.assertTrue(any("privacy" in e for e in errors), errors)


class SampleTest(unittest.TestCase):
    def test_sample_is_self_authored_and_chaptered(self) -> None:
        text = rb.build_sample_text()
        self.assertTrue(text.startswith("第一章 渡口\n"))
        self.assertIn("第二章 归途\n", text)
        self.assertGreaterEqual(len(text), 40_000)
        self.assertNotIn("\r", text)
        for sentence in rb.synthetic_sentences_for_privacy_audit():
            self.assertIn(sentence, text)

    def test_sample_contains_no_real_book_marker(self) -> None:
        text = rb.build_sample_text()
        self.assertNotIn("校花的贴身高手", text)
        self.assertNotIn("鱼人二代", text)


if __name__ == "__main__":
    unittest.main()
