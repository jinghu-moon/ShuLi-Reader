"""Negative controls for the device report auditor (A05)."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_device_tests as runner


PASSING = """INSTRUMENTATION_STATUS: class=com.example.Suite
INSTRUMENTATION_STATUS: current=1
INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS: stream=
INSTRUMENTATION_STATUS: test=oneCase
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class=com.example.Suite
INSTRUMENTATION_STATUS: current=1
INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS: stream=.
INSTRUMENTATION_STATUS: test=oneCase
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_RESULT: stream=

Time: 1.2

OK (1 test)

INSTRUMENTATION_CODE: -1
"""


class DeviceAuditTest(unittest.TestCase):
    def test_passing_suite_needs_finished_method_and_ok_marker(self) -> None:
        summary = runner.audit_instrumentation(PASSING, ["oneCase"])
        self.assertEqual(1, summary["tests"])
        self.assertEqual(1, summary["okCount"])

    def test_empty_output_is_rejected(self) -> None:
        with self.assertRaises(runner.DeviceRunError):
            runner.audit_instrumentation("", [])

    def test_missing_ok_marker_is_rejected(self) -> None:
        with self.assertRaisesRegex(runner.DeviceRunError, "OK \\(N tests\\)"):
            runner.audit_instrumentation(PASSING.split("OK (1 test)")[0], ["oneCase"])

    def test_zero_tests_marker_is_rejected(self) -> None:
        output = PASSING.replace("OK (1 test)", "OK (0 tests)")
        with self.assertRaisesRegex(runner.DeviceRunError, "OK count"):
            runner.audit_instrumentation(output, [])

    def test_expected_method_must_have_run(self) -> None:
        with self.assertRaisesRegex(runner.DeviceRunError, "did not run"):
            runner.audit_instrumentation(PASSING, ["anotherCase"])

    def test_failed_method_is_rejected_even_with_other_success(self) -> None:
        failed = PASSING.replace("INSTRUMENTATION_STATUS_CODE: 0", "INSTRUMENTATION_STATUS_CODE: -2")
        with self.assertRaisesRegex(runner.DeviceRunError, "failures"):
            runner.audit_instrumentation(failed, ["oneCase"])

    def test_crashed_process_is_rejected(self) -> None:
        output = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
        with self.assertRaisesRegex(runner.DeviceRunError, "crashed"):
            runner.audit_instrumentation(output, [])


if __name__ == "__main__":
    unittest.main()
