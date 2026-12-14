"""Unit tests for the unified Test Stand CLI (tools/test_stand.py)."""

from __future__ import annotations

import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

try:
    from ._support import ensure_tools_on_path
except ImportError:
    from _support import ensure_tools_on_path

ensure_tools_on_path()

import test_stand


class SuiteSelectionAndPlanTests(unittest.TestCase):
    def test_suite_selection_defaults_commas_repeats_and_validation(self) -> None:
        self.assertEqual(
            test_stand.parse_suite_selection(None),
            ["bridge", "companion", "rust", "hosts", "tools"],
        )
        self.assertEqual(
            test_stand.parse_suite_selection(["all"]),
            ["bridge", "companion", "rust", "hosts", "tools"],
        )
        self.assertEqual(
            test_stand.parse_suite_selection(["tools,hosts,bridge"]),
            ["tools", "hosts", "bridge"],
        )
        self.assertEqual(
            test_stand.parse_suite_selection([" Bridge ", "tools,bridge", "rust"]),
            ["bridge", "tools", "rust"],
        )
        for bad in (["unknown"], [""], ["bridge,"], ["bridge,invalid"]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                test_stand.parse_suite_selection(bad)

    def test_companion_plan_adapts_to_dart_test_yaml(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            companion = root / "apple-watch-companion"
            companion.mkdir()

            fast_plain = test_stand.resolve_suite_plan("companion", "fast", root=root)
            self.assertEqual(len(fast_plain.steps), 2)
            self.assertEqual(fast_plain.steps[0].args, ("flutter", "analyze"))
            self.assertEqual(fast_plain.steps[1].args, ("flutter", "test", "-r", "expanded"))

            slow_plain = test_stand.resolve_suite_plan("companion", "slow", root=root)
            self.assertEqual(slow_plain.steps, ())
            self.assertIsNotNone(slow_plain.skip_note)

            (companion / "dart_test.yaml").write_text("tags:\n  slow:\n", encoding="utf-8")

            fast_tagged = test_stand.resolve_suite_plan("companion", "fast", root=root)
            self.assertEqual(
                fast_tagged.steps[1].args,
                ("flutter", "test", "-r", "expanded", "-x", "slow"),
            )

            full_tagged = test_stand.resolve_suite_plan("companion", "full", root=root)
            self.assertEqual(
                full_tagged.steps[1].args,
                ("flutter", "test", "-r", "expanded"),
            )

            slow_tagged = test_stand.resolve_suite_plan("companion", "slow", root=root)
            self.assertEqual(len(slow_tagged.steps), 1)
            self.assertEqual(
                slow_tagged.steps[0].args,
                ("flutter", "test", "-r", "expanded", "-t", "slow"),
            )

    def test_rust_plan_runs_full_workspace_across_platforms_and_tiers(self) -> None:
        for system in ("Linux", "Darwin", "Windows"):
            self.assertEqual(test_stand.rust_workspace_test_excludes(system), ())

        mac_fast = test_stand.resolve_suite_plan("rust", "fast", system="Darwin")
        self.assertEqual(len(mac_fast.steps), 1)
        self.assertNotIn("--exclude", mac_fast.steps[0].args)
        self.assertNotIn("watch-transport-linux", mac_fast.steps[0].args)
        self.assertEqual(mac_fast.steps[0].args[1:], ("test", "--workspace", "--locked"))

        linux_full = test_stand.resolve_suite_plan("rust", "full", system="Linux")
        self.assertEqual(len(linux_full.steps), 2)
        self.assertNotIn("watch-transport-linux", linux_full.steps[0].args)
        self.assertEqual(
            linux_full.steps[1].args[1:],
            ("clippy", "--workspace", "--all-targets", "--locked", "--", "-D", "warnings"),
        )

        slow = test_stand.resolve_suite_plan("rust", "slow", system="Darwin")
        self.assertEqual(slow.steps, ())
        self.assertIsNotNone(slow.skip_note)

    def test_hosts_plan_bootstraps_desktop_runtime_only_when_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            missing_plan = test_stand.resolve_suite_plan(
                "hosts", "fast", root=root, system="Darwin", python_executable="python3"
            )
            self.assertEqual(len(missing_plan.steps), 2)
            self.assertEqual(missing_plan.steps[0].args, ("./gradlew", ":core:desktopRuntime"))
            self.assertEqual(
                missing_plan.steps[1].args,
                ("python3", "tools/build_linux_protocol.py", "--test"),
            )

            runtime_dir = root / "apple-watch-bridge/core/build/desktop-runtime"
            runtime_dir.mkdir(parents=True)
            (runtime_dir / "bcprov.jar").write_bytes(b"jar")

            present_plan = test_stand.resolve_suite_plan(
                "hosts", "fast", root=root, system="Darwin", python_executable="python3"
            )
            self.assertEqual(len(present_plan.steps), 1)
            self.assertEqual(
                present_plan.steps[0].args,
                ("python3", "tools/build_linux_protocol.py", "--test"),
            )


class OutputParserTests(unittest.TestCase):
    def test_parse_junit_xml_dirs_aggregates_all_modules(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            core = root / "core/build/test-results/test"
            hal = root / "hal/build/test-results/testDebugUnitTest"
            core.mkdir(parents=True)
            hal.mkdir(parents=True)
            (core / "TEST-One.xml").write_text(
                '<?xml version="1.0"?>'
                '<testsuite name="One" tests="10" skipped="1" failures="2" errors="1"/>',
                encoding="utf-8",
            )
            (hal / "TEST-Wrapped.xml").write_text(
                '<?xml version="1.0"?>'
                '<testsuites>'
                '<testsuite name="Two" tests="5" skipped="0" failures="0" errors="0"/>'
                '<testsuite name="Three" tests="4" disabled="1" failures="0" errors="0"/>'
                '</testsuites>',
                encoding="utf-8",
            )
            (hal / "binary.bin").write_bytes(b"\x00\x01\x02")

            counts = test_stand.parse_junit_xml_dirs([core, hal, root / "missing"])
            self.assertEqual(counts, test_stand.TestCounts(passed=14, failed=3, skipped=2))

    def test_parse_flutter_test_output_expanded_compact_and_machine(self) -> None:
        expanded = (
            "00:00 +0: loading test/foo_test.dart\n"
            "00:01 +12: widget renders\n"
            "\x1b[32m00:03 +42 ~3 -2: Some tests failed.\x1b[0m\n"
        )
        self.assertEqual(
            test_stand.parse_flutter_test_output(expanded),
            test_stand.TestCounts(passed=42, failed=2, skipped=3),
        )

        compact = "00:00 +0: loading\r00:01 +5: ok\r00:02 +19: All tests passed!\n"
        self.assertEqual(
            test_stand.parse_flutter_test_output(compact),
            test_stand.TestCounts(passed=19, failed=0, skipped=0),
        )

        load_fail = "00:00 -1: loading test/broken.dart [E]\n"
        self.assertEqual(
            test_stand.parse_flutter_test_output(load_fail),
            test_stand.TestCounts(passed=0, failed=1, skipped=0),
        )

        machine = "\n".join(
            [
                json.dumps({"type": "testStart", "test": {"id": 1, "name": "loading test/a.dart"}}),
                json.dumps({"type": "testDone", "testID": 1, "result": "success", "skipped": False, "hidden": True}),
                json.dumps({"type": "testStart", "test": {"id": 2, "name": "passes"}}),
                json.dumps({"type": "testDone", "testID": 2, "result": "success", "skipped": False, "hidden": False}),
                json.dumps({"type": "testStart", "test": {"id": 3, "name": "skips"}}),
                json.dumps({"type": "testDone", "testID": 3, "result": "success", "skipped": True, "hidden": False}),
                json.dumps({"type": "testStart", "test": {"id": 4, "name": "fails"}}),
                json.dumps({"type": "testDone", "testID": 4, "result": "failure", "skipped": False, "hidden": False}),
            ]
        )
        self.assertEqual(
            test_stand.parse_flutter_test_output(machine),
            test_stand.TestCounts(passed=1, failed=1, skipped=1),
        )

    def test_parse_cargo_test_output_sums_across_crates(self) -> None:
        cargo_out = (
            "running 14 tests\n"
            "test result: ok. 14 passed; 0 failed; 1 ignored; 0 measured; 0 filtered out\n"
            "running 8 tests\n"
            "test result: FAILED. 6 passed; 2 failed; 0 ignored; 0 measured; 0 filtered out\n"
            "   Doc-tests watch_core\n"
            "test result: ok. 3 passed; 0 failed; 2 ignored; 0 measured; 0 filtered out\n"
        )
        self.assertEqual(
            test_stand.parse_cargo_test_output(cargo_out),
            test_stand.TestCounts(passed=23, failed=2, skipped=3),
        )

    def test_parse_unittest_output_handles_ok_skips_and_failures(self) -> None:
        ok_out = "......\n----------------------------------------------------------------------\nRan 120 tests in 3.501s\n\nOK\n"
        self.assertEqual(
            test_stand.parse_unittest_output(ok_out),
            test_stand.TestCounts(passed=120, failed=0, skipped=0),
        )

        skip_out = "Ran 20 tests in 0.412s\n\nOK (skipped=2)\n"
        self.assertEqual(
            test_stand.parse_unittest_output(skip_out),
            test_stand.TestCounts(passed=18, failed=0, skipped=2),
        )

        fail_out = "Ran 25 tests in 1.000s\n\nFAILED (failures=2, errors=1, skipped=3, unexpected successes=1)\n"
        self.assertEqual(
            test_stand.parse_unittest_output(fail_out),
            test_stand.TestCounts(passed=18, failed=4, skipped=3),
        )

    def test_parse_hosts_output_counts_pass_lines_and_failures(self) -> None:
        hosts_out = (
            "Desktop protocol host: PASS\n"
            "Linux HCI diagnostics tests passed\n"
            "Linux secret store: PASS\n"
        )
        self.assertEqual(
            test_stand.parse_hosts_output(hosts_out, exit_code=0, fallback_total=9),
            test_stand.TestCounts(passed=3, failed=0, skipped=0),
        )
        self.assertEqual(
            test_stand.parse_hosts_output("", exit_code=0, fallback_total=9),
            test_stand.TestCounts(passed=9, failed=0, skipped=0),
        )
        self.assertEqual(
            test_stand.parse_hosts_output(hosts_out, exit_code=1, fallback_total=9),
            test_stand.TestCounts(passed=3, failed=1, skipped=0),
        )

    def test_hosts_fallback_counts_only_test_runners(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            test_dir = root / "linux-watch-host/test/dev/applewatchandroid/bridge"
            test_dir.mkdir(parents=True)
            (test_dir / "DesktopTestSupport.java").write_text("class DesktopTestSupport {}", encoding="utf-8")
            (test_dir / "AlphaTest.java").write_text("class AlphaTest {}", encoding="utf-8")
            (test_dir / "BetaTest.java").write_text("class BetaTest {}", encoding="utf-8")
            runtime_dir = root / "apple-watch-bridge/core/build/desktop-runtime"
            runtime_dir.mkdir(parents=True)
            (runtime_dir / "bcprov.jar").write_bytes(b"jar")

            plan = test_stand.resolve_suite_plan("hosts", "fast", root=root, system="Darwin")
            result = test_stand.run_suite(
                plan,
                root=root,
                runner=lambda step, verbose: test_stand.CommandRunResult(0, ""),
            )
            self.assertEqual(result.status, "PASSED")
            self.assertEqual(result.passed, 2)


class CliAndExecutionTests(unittest.TestCase):
    def test_list_flag_prints_catalog_without_running_commands(self) -> None:
        called: list[test_stand.CommandStep] = []

        def fake_runner(step: test_stand.CommandStep, verbose: bool) -> test_stand.CommandRunResult:
            called.append(step)
            return test_stand.CommandRunResult(0, "")

        stdout = io.StringIO()
        with contextlib.redirect_stdout(stdout):
            code = test_stand.main(["--list"], system="Darwin", runner=fake_runner)

        self.assertEqual(code, 0)
        self.assertEqual(called, [])
        text = stdout.getvalue()
        for suite in ("bridge", "companion", "rust", "hosts", "tools"):
            self.assertIn(f"[{suite}]", text)
        self.assertIn("verifyBridge --warning-mode all", text)
        self.assertIn("SKIPPED", text)

    def test_json_schema_and_exit_code_on_success(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml_dir = root / "apple-watch-bridge/core/build/test-results/test"
            xml_dir.mkdir(parents=True)
            (xml_dir / "TEST-Core.xml").write_text(
                '<testsuite name="Core" tests="12" skipped="1" failures="0" errors="0"/>',
                encoding="utf-8",
            )
            json_out = root / "reports/summary.json"

            def fake_runner(step: test_stand.CommandStep, verbose: bool) -> test_stand.CommandRunResult:
                if step.parse_kind == "unittest":
                    return test_stand.CommandRunResult(0, "Ran 5 tests in 0.100s\n\nOK\n")
                return test_stand.CommandRunResult(0, "BUILD SUCCESSFUL\n")

            stdout = io.StringIO()
            with contextlib.redirect_stdout(stdout):
                code = test_stand.main(
                    ["--suite", "bridge,tools", "--tier", "fast", "--json", str(json_out)],
                    root=root,
                    system="Darwin",
                    runner=fake_runner,
                )

            self.assertEqual(code, 0)
            self.assertIn("TOTAL", stdout.getvalue())
            payload = json.loads(json_out.read_text(encoding="utf-8"))
            self.assertEqual(
                set(payload.keys()),
                {"schema", "gitRev", "tier", "startedAt", "totalDurationSeconds", "passed", "suites"},
            )
            self.assertEqual(payload["schema"], 1)
            self.assertEqual(payload["tier"], "fast")
            self.assertTrue(payload["passed"])
            self.assertEqual(len(payload["suites"]), 2)

            bridge_entry, tools_entry = payload["suites"]
            expected_suite_keys = {
                "name",
                "status",
                "passed",
                "failed",
                "skipped",
                "durationSeconds",
                "command",
                "exitCode",
                "note",
            }
            self.assertEqual(set(bridge_entry.keys()), expected_suite_keys)
            self.assertEqual(bridge_entry["name"], "bridge")
            self.assertEqual(bridge_entry["status"], "PASSED")
            self.assertEqual(bridge_entry["passed"], 11)
            self.assertEqual(bridge_entry["skipped"], 1)
            self.assertEqual(bridge_entry["exitCode"], 0)

            self.assertEqual(set(tools_entry.keys()), expected_suite_keys)
            self.assertEqual(tools_entry["name"], "tools")
            self.assertEqual(tools_entry["passed"], 5)

    def test_fail_fast_aborts_remaining_suites_and_exits_nonzero(self) -> None:
        executed: list[str] = []

        def fake_runner(step: test_stand.CommandStep, verbose: bool) -> test_stand.CommandRunResult:
            executed.append(step.label or step.args[0])
            if step.parse_kind == "cargo":
                return test_stand.CommandRunResult(
                    101,
                    "test result: FAILED. 3 passed; 1 failed; 0 ignored; 0 measured; 0 filtered out\n",
                )
            return test_stand.CommandRunResult(0, "Ran 10 tests in 0.1s\n\nOK\n")

        with tempfile.TemporaryDirectory() as tmp:
            json_out = Path(tmp) / "fail_fast.json"
            stdout, stderr = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                code = test_stand.main(
                    ["--suite", "rust,tools", "--tier", "fast", "--fail-fast", "--json", str(json_out)],
                    root=Path(tmp),
                    system="Darwin",
                    runner=fake_runner,
                )

            self.assertEqual(code, 1)
            self.assertEqual(executed, ["cargo test"])
            payload = json.loads(json_out.read_text(encoding="utf-8"))
            self.assertFalse(payload["passed"])
            self.assertEqual(payload["suites"][0]["status"], "FAILED")
            self.assertEqual(payload["suites"][0]["passed"], 3)
            self.assertEqual(payload["suites"][0]["failed"], 1)
            self.assertEqual(payload["suites"][0]["exitCode"], 101)
            self.assertEqual(payload["suites"][1]["status"], "SKIPPED")
            self.assertIsNone(payload["suites"][1]["exitCode"])
            self.assertIn("fail-fast", payload["suites"][1]["note"])

    def test_without_fail_fast_runs_all_suites_and_reports_clippy_failure(self) -> None:
        executed: list[str] = []

        def fake_runner(step: test_stand.CommandStep, verbose: bool) -> test_stand.CommandRunResult:
            executed.append(step.label or step.args[0])
            if step.label == "cargo test":
                return test_stand.CommandRunResult(
                    0,
                    "test result: ok. 15 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n",
                )
            if step.label == "cargo clippy":
                return test_stand.CommandRunResult(101, "error: clippy warning\n")
            if step.parse_kind == "unittest":
                return test_stand.CommandRunResult(0, "Ran 7 tests in 0.05s\n\nOK\n")
            return test_stand.CommandRunResult(0, "")

        with tempfile.TemporaryDirectory() as tmp:
            json_out = Path(tmp) / "full.json"
            stdout, stderr = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                code = test_stand.main(
                    ["--suite", "rust,tools", "--tier", "full", "--json", str(json_out)],
                    root=Path(tmp),
                    system="Darwin",
                    runner=fake_runner,
                )

            self.assertEqual(code, 1)
            self.assertEqual(executed, ["cargo test", "cargo clippy", "unittest tools/tests"])
            payload = json.loads(json_out.read_text(encoding="utf-8"))
            self.assertFalse(payload["passed"])
            self.assertEqual(payload["suites"][0]["status"], "FAILED")
            self.assertEqual(payload["suites"][0]["passed"], 15)
            self.assertIn("cargo clippy", payload["suites"][0]["note"])
            self.assertEqual(payload["suites"][1]["status"], "PASSED")
            self.assertEqual(payload["suites"][1]["passed"], 7)

    def test_slow_tier_skips_cleanly_when_no_slow_suites_configured(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "apple-watch-companion").mkdir()
            json_out = root / "slow.json"
            stdout = io.StringIO()
            with contextlib.redirect_stdout(stdout):
                code = test_stand.main(
                    ["--tier", "slow", "--json", str(json_out)],
                    root=root,
                    system="Darwin",
                )
            self.assertEqual(code, 0)
            payload = json.loads(json_out.read_text(encoding="utf-8"))
            self.assertTrue(payload["passed"])
            self.assertTrue(all(s["status"] == "SKIPPED" for s in payload["suites"]))
            self.assertEqual(payload["suites"][0]["note"], "No slow-only Bridge tier")


if __name__ == "__main__":
    unittest.main()
