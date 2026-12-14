#!/usr/bin/env python3
"""Unified local Test Stand CLI for Apple Watch Android Bridge & Companion.

Pure Python 3.11+ standard-library orchestrator across Bridge (Gradle/JUnit),
Companion (Flutter), Rust workspace (Cargo), Linux/Desktop protocol hosts, and
Python tooling unit tests.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from datetime import datetime, timezone
import json
from pathlib import Path
import platform
import re
import shlex
import shutil
import subprocess
import sys
import time
from typing import Callable, Sequence
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SCHEMA_VERSION = 1

ALL_SUITES: tuple[str, ...] = ("bridge", "companion", "rust", "hosts", "tools")
VALID_SUITE_CHOICES: frozenset[str] = frozenset(("all", *ALL_SUITES))
TIERS: tuple[str, ...] = ("fast", "full", "slow")

BRIDGE_JUNIT_DIRS: tuple[str, ...] = (
    "apple-watch-bridge/core/build/test-results/test",
    "apple-watch-bridge/protocol-runtime/build/test-results/test",
    "apple-watch-bridge/app/build/test-results/testDebugUnitTest",
    "apple-watch-bridge/hal/build/test-results/testDebugUnitTest",
)

SUITE_DESCRIPTIONS: dict[str, str] = {
    "bridge": "Bridge JVM & Android unit tests via Gradle :verifyBridge (core, protocol-runtime, app, hal)",
    "companion": "Flutter Companion static analysis and Dart/widget test suite",
    "rust": "Rust workspace unit tests (plus strict clippy in full tier)",
    "hosts": "Desktop/Linux protocol runtime build and standalone Java host regressions",
    "tools": "Repository Python tooling unit tests under tools/tests/",
}

_ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
_FLUTTER_PROGRESS_RE = re.compile(
    r"^\s*\d+:\d+(?:\s+\+(\d+))?(?:\s+~(\d+))?(?:\s+-(\d+))?(?:\s*:|$)"
)
_CARGO_RESULT_RE = re.compile(
    r"test result:\s+(?:ok|FAILED)\.\s+(\d+)\s+passed;\s+(\d+)\s+failed;\s+(\d+)\s+ignored;"
)
_UNITTEST_RAN_RE = re.compile(r"^Ran\s+(\d+)\s+tests?\s+in\s+[\d.]+s\s*$", re.MULTILINE)
_UNITTEST_STATUS_RE = re.compile(r"^(OK|FAILED)(?:\s+\(([^)]*)\))?\s*$", re.MULTILINE)
_HOSTS_PASS_RE = re.compile(r"(?::\s*PASS|\btests passed)\s*$", re.IGNORECASE)


@dataclass(frozen=True)
class TestCounts:
    passed: int = 0
    failed: int = 0
    skipped: int = 0


@dataclass(frozen=True)
class CommandStep:
    args: tuple[str, ...]
    cwd: Path
    parse_kind: str | None = None
    label: str | None = None

    def display_command(self) -> str:
        return " ".join(shlex.quote(arg) for arg in self.args)


@dataclass(frozen=True)
class SuitePlan:
    name: str
    description: str
    steps: tuple[CommandStep, ...]
    skip_note: str | None = None

    def display_command(self) -> str:
        if not self.steps:
            return ""
        return " && ".join(step.display_command() for step in self.steps)


@dataclass
class SuiteResult:
    name: str
    status: str
    passed: int
    failed: int
    skipped: int
    duration_seconds: float
    command: str
    exit_code: int | None
    note: str = ""

    def to_dict(self) -> dict[str, object]:
        return {
            "name": self.name,
            "status": self.status,
            "passed": self.passed,
            "failed": self.failed,
            "skipped": self.skipped,
            "durationSeconds": round(self.duration_seconds, 3),
            "command": self.command,
            "exitCode": self.exit_code,
            "note": self.note,
        }


@dataclass(frozen=True)
class CommandRunResult:
    exit_code: int
    output: str


RunnerFn = Callable[[CommandStep, bool], CommandRunResult]


def strip_ansi(text: str) -> str:
    return _ANSI_RE.sub("", text)


def git_revision(root: Path = ROOT) -> str:
    if not (root / ".git").exists():
        return "unknown"
    try:
        proc = subprocess.run(
            ["git", "-C", str(root), "rev-parse", "--short=12", "HEAD"],
            check=True,
            capture_output=True,
            text=True,
        )
    except (OSError, subprocess.CalledProcessError):
        return "unknown"
    rev = (proc.stdout or "").strip()
    if 7 <= len(rev) <= 40 and all(ch in "0123456789abcdefABCDEF" for ch in rev):
        return rev.lower()
    return "unknown"


def rust_workspace_test_excludes(system: str | None = None) -> tuple[str, ...]:
    """Return Cargo workspace exclusions for host-sensitive tests.

    Linux- and Windows-only tests in watch-transport-linux are gated with #[cfg(...)],
    so the full workspace test suite runs across Linux, macOS, and Windows.
    """
    del system
    return ()


def resolve_cargo_executable(system: str | None = None) -> str:
    current = platform.system() if system is None else system
    found = shutil.which("cargo")
    if found:
        return "cargo"
    candidate = Path.home() / (".cargo/bin/cargo.exe" if current == "Windows" else ".cargo/bin/cargo")
    if candidate.is_file():
        return str(candidate)
    return "cargo"


def resolve_gradlew_executable(root: Path = ROOT, system: str | None = None) -> str:
    current = platform.system() if system is None else system
    if current == "Windows":
        return str(root / "apple-watch-bridge/gradlew.bat")
    return "./gradlew"


def parse_suite_selection(raw_values: Sequence[str] | None) -> list[str]:
    """Parse comma-separated and/or repeated --suite values into deduplicated suite names."""
    if not raw_values:
        return list(ALL_SUITES)

    selected: list[str] = []
    seen: set[str] = set()
    for raw in raw_values:
        parts = [part.strip().lower() for part in raw.split(",")]
        if not parts or any(not part for part in parts):
            raise ValueError(f"Invalid empty suite token in {raw!r}")
        for token in parts:
            if token not in VALID_SUITE_CHOICES:
                choices = ", ".join(("all", *ALL_SUITES))
                raise ValueError(f"Unknown suite {token!r}; valid choices: {choices}")
            expanded = ALL_SUITES if token == "all" else (token,)
            for suite in expanded:
                if suite not in seen:
                    seen.add(suite)
                    selected.append(suite)
    return selected


def bridge_junit_dirs(root: Path = ROOT) -> tuple[Path, ...]:
    return tuple(root / rel for rel in BRIDGE_JUNIT_DIRS)


def parse_junit_xml_dirs(dirs: Sequence[Path]) -> TestCounts:
    """Aggregate passed/failed/skipped counts across JUnit XML reports."""
    total_tests = 0
    total_skipped = 0
    total_failed = 0

    for directory in dirs:
        if not directory.is_dir():
            continue
        for xml_path in sorted(directory.rglob("*.xml")):
            try:
                tree = ET.parse(xml_path)
            except (ET.ParseError, OSError):
                continue
            root_elem = tree.getroot()
            if root_elem.tag == "testsuite":
                suites = [root_elem]
            elif root_elem.tag == "testsuites":
                suites = list(root_elem.findall("testsuite"))
            else:
                continue
            for elem in suites:
                tests = int(elem.attrib.get("tests", "0") or 0)
                skipped = int(elem.attrib.get("skipped", "0") or 0) + int(
                    elem.attrib.get("disabled", "0") or 0
                )
                failures = int(elem.attrib.get("failures", "0") or 0)
                errors = int(elem.attrib.get("errors", "0") or 0)
                total_tests += tests
                total_skipped += skipped
                total_failed += failures + errors

    passed = max(0, total_tests - total_skipped - total_failed)
    return TestCounts(passed=passed, failed=total_failed, skipped=total_skipped)


def parse_flutter_test_output(output: str) -> TestCounts:
    """Parse exact passed/failed/skipped counts from Flutter test output.

    Supports ``-r expanded``, ``-r compact``, and ``--machine`` JSON-line output.
    """
    clean = strip_ansi(output)

    # Support --machine JSON event stream if present.
    hidden_ids: set[int] = set()
    machine_events = 0
    machine_passed = 0
    machine_failed = 0
    machine_skipped = 0
    for line in clean.splitlines():
        stripped = line.strip()
        if not stripped.startswith("{"):
            continue
        try:
            event = json.loads(stripped)
        except json.JSONDecodeError:
            continue
        if not isinstance(event, dict) or "type" not in event:
            continue
        event_type = event.get("type")
        if event_type == "testStart":
            test_info = event.get("test")
            if isinstance(test_info, dict) and isinstance(test_info.get("id"), int):
                machine_events += 1
                if test_info.get("name", "").startswith("loading "):
                    hidden_ids.add(test_info["id"])
        elif event_type == "testDone":
            machine_events += 1
            test_id = event.get("testID")
            if event.get("hidden") or test_id in hidden_ids:
                continue
            if event.get("skipped"):
                machine_skipped += 1
            elif event.get("result") == "success":
                machine_passed += 1
            else:
                machine_failed += 1
    if machine_events > 0:
        return TestCounts(passed=machine_passed, failed=machine_failed, skipped=machine_skipped)

    last_match: re.Match[str] | None = None
    for segment in re.split(r"[\r\n]+", clean):
        match = _FLUTTER_PROGRESS_RE.match(segment)
        if match and any(match.groups()):
            last_match = match

    if last_match is None:
        return TestCounts()

    passed = int(last_match.group(1) or 0)
    skipped = int(last_match.group(2) or 0)
    failed = int(last_match.group(3) or 0)
    return TestCounts(passed=passed, failed=failed, skipped=skipped)


def parse_cargo_test_output(output: str) -> TestCounts:
    """Sum ``test result:`` lines across all Cargo test binaries and doc-tests."""
    clean = strip_ansi(output)
    passed = 0
    failed = 0
    skipped = 0
    for match in _CARGO_RESULT_RE.finditer(clean):
        passed += int(match.group(1))
        failed += int(match.group(2))
        skipped += int(match.group(3))
    return TestCounts(passed=passed, failed=failed, skipped=skipped)


def parse_unittest_output(output: str) -> TestCounts:
    """Parse Python unittest verbose or standard output into exact counts."""
    clean = strip_ansi(output)
    ran_matches = list(_UNITTEST_RAN_RE.finditer(clean))
    if not ran_matches:
        return TestCounts()
    last_ran = ran_matches[-1]
    total = int(last_ran.group(1))

    trailing = clean[last_ran.end():]
    status_match = _UNITTEST_STATUS_RE.search(trailing)
    failures = 0
    errors = 0
    skipped = 0
    unexpected_successes = 0
    if status_match and status_match.group(2):
        details = status_match.group(2)
        for key, value in re.findall(r"([a-zA-Z ]+)=(\d+)", details):
            name = key.strip().lower()
            count = int(value)
            if name == "failures":
                failures += count
            elif name == "errors":
                errors += count
            elif name == "skipped":
                skipped += count
            elif name == "unexpected successes":
                unexpected_successes += count

    failed = failures + errors + unexpected_successes
    passed = max(0, total - failed - skipped)
    return TestCounts(passed=passed, failed=failed, skipped=skipped)


def parse_hosts_output(output: str, exit_code: int, fallback_total: int = 0) -> TestCounts:
    """Parse standalone Java host regression test output from build_linux_protocol.py --test."""
    clean = strip_ansi(output)
    pass_lines = sum(1 for line in clean.splitlines() if _HOSTS_PASS_RE.search(line.strip()))
    if exit_code == 0:
        passed = pass_lines if pass_lines > 0 else fallback_total
        return TestCounts(passed=passed, failed=0, skipped=0)
    return TestCounts(passed=pass_lines, failed=1, skipped=0)


def resolve_suite_plan(
    suite: str,
    tier: str,
    root: Path = ROOT,
    system: str | None = None,
    python_executable: str | None = None,
) -> SuitePlan:
    """Build the ordered command plan for a given suite and tier."""
    if suite not in SUITE_DESCRIPTIONS:
        raise ValueError(f"Unknown suite: {suite}")
    if tier not in TIERS:
        raise ValueError(f"Unknown tier: {tier}")

    current_os = platform.system() if system is None else system
    python_exe = python_executable or sys.executable
    gradlew = resolve_gradlew_executable(root, current_os)
    description = SUITE_DESCRIPTIONS[suite]

    if suite == "bridge":
        if tier == "slow":
            return SuitePlan(suite, description, (), skip_note="No slow-only Bridge tier")
        step = CommandStep(
            args=(gradlew, "verifyBridge", "--warning-mode", "all"),
            cwd=root / "apple-watch-bridge",
            parse_kind="gradle_junit",
            label="gradlew verifyBridge",
        )
        return SuitePlan(suite, description, (step,))

    if suite == "companion":
        companion_dir = root / "apple-watch-companion"
        has_dart_test_yaml = (companion_dir / "dart_test.yaml").is_file()
        if tier == "slow":
            if not has_dart_test_yaml:
                return SuitePlan(
                    suite,
                    description,
                    (),
                    skip_note="No slow-only Companion tier (dart_test.yaml not configured)",
                )
            step = CommandStep(
                args=("flutter", "test", "-r", "expanded", "-t", "slow"),
                cwd=companion_dir,
                parse_kind="flutter",
                label="flutter test -t slow",
            )
            return SuitePlan(suite, description, (step,))

        analyze_step = CommandStep(
            args=("flutter", "analyze"),
            cwd=companion_dir,
            parse_kind=None,
            label="flutter analyze",
        )
        test_args = ["flutter", "test", "-r", "expanded"]
        if tier == "fast" and has_dart_test_yaml:
            test_args.extend(["-x", "slow"])
        test_step = CommandStep(
            args=tuple(test_args),
            cwd=companion_dir,
            parse_kind="flutter",
            label="flutter test",
        )
        return SuitePlan(suite, description, (analyze_step, test_step))

    if suite == "rust":
        if tier == "slow":
            return SuitePlan(suite, description, (), skip_note="No slow-only Rust tier")
        cargo = resolve_cargo_executable(current_os)
        excludes = rust_workspace_test_excludes(current_os)
        test_step = CommandStep(
            args=(cargo, "test", "--workspace", "--locked", *excludes),
            cwd=root,
            parse_kind="cargo",
            label="cargo test",
        )
        if tier == "fast":
            return SuitePlan(suite, description, (test_step,))
        clippy_step = CommandStep(
            args=(
                cargo,
                "clippy",
                "--workspace",
                "--all-targets",
                "--locked",
                "--",
                "-D",
                "warnings",
            ),
            cwd=root,
            parse_kind=None,
            label="cargo clippy",
        )
        return SuitePlan(suite, description, (test_step, clippy_step))

    if suite == "hosts":
        if tier == "slow":
            return SuitePlan(suite, description, (), skip_note="No slow-only Hosts tier")
        desktop_runtime = root / "apple-watch-bridge/core/build/desktop-runtime"
        has_runtime_jars = desktop_runtime.is_dir() and any(desktop_runtime.glob("*.jar"))
        steps: list[CommandStep] = []
        if not has_runtime_jars:
            steps.append(
                CommandStep(
                    args=(gradlew, ":core:desktopRuntime"),
                    cwd=root / "apple-watch-bridge",
                    parse_kind=None,
                    label="gradlew :core:desktopRuntime",
                )
            )
        steps.append(
            CommandStep(
                args=(python_exe, "tools/build_linux_protocol.py", "--test"),
                cwd=root,
                parse_kind="hosts",
                label="build_linux_protocol.py --test",
            )
        )
        return SuitePlan(suite, description, tuple(steps))

    if suite == "tools":
        if tier == "slow":
            return SuitePlan(suite, description, (), skip_note="No slow-only Tools tier")
        step = CommandStep(
            args=(python_exe, "-m", "unittest", "discover", "-s", "tools/tests", "-p", "test_*.py", "-v"),
            cwd=root,
            parse_kind="unittest",
            label="unittest tools/tests",
        )
        return SuitePlan(suite, description, (step,))

    raise AssertionError(f"Unhandled suite: {suite}")


def default_command_runner(step: CommandStep, verbose: bool) -> CommandRunResult:
    """Execute a subprocess step, streaming live when verbose and always capturing output."""
    cmd = list(step.args)
    if platform.system() == "Windows":
        resolved = shutil.which(cmd[0])
        if resolved:
            cmd[0] = resolved

    try:
        if verbose:
            proc = subprocess.Popen(
                cmd,
                cwd=step.cwd,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
            )
            chunks: list[str] = []
            assert proc.stdout is not None
            for line in proc.stdout:
                sys.stdout.write(line)
                sys.stdout.flush()
                chunks.append(line)
            proc.wait()
            return CommandRunResult(exit_code=proc.returncode, output="".join(chunks))

        completed = subprocess.run(
            cmd,
            cwd=step.cwd,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            check=False,
        )
        return CommandRunResult(exit_code=completed.returncode, output=completed.stdout or "")
    except FileNotFoundError as exc:
        return CommandRunResult(exit_code=127, output=f"Executable not found: {exc}\n")


def _print_failure_tail(suite: str, step: CommandStep, output: str, max_lines: int = 80) -> None:
    lines = strip_ansi(output).splitlines()
    tail = lines[-max_lines:] if len(lines) > max_lines else lines
    sys.stderr.write(f"\n--- [{suite}] failed step: {step.display_command()} ---\n")
    if tail:
        sys.stderr.write("\n".join(tail) + "\n")
    else:
        sys.stderr.write("(no command output captured)\n")
    sys.stderr.write(f"--- end [{suite}] output ---\n")
    sys.stderr.flush()


def run_suite(
    plan: SuitePlan,
    *,
    root: Path = ROOT,
    verbose: bool = False,
    runner: RunnerFn = default_command_runner,
) -> SuiteResult:
    """Execute a resolved SuitePlan and return its structured SuiteResult."""
    if plan.skip_note is not None or not plan.steps:
        return SuiteResult(
            name=plan.name,
            status="SKIPPED",
            passed=0,
            failed=0,
            skipped=0,
            duration_seconds=0.0,
            command=plan.display_command(),
            exit_code=None,
            note=plan.skip_note or "Skipped",
        )

    started = time.monotonic()
    counts = TestCounts()
    last_exit_code = 0
    note = ""

    host_test_dir = root / "linux-watch-host/test"
    host_fallback_total = (
        len(list(host_test_dir.rglob("*Test.java"))) if host_test_dir.is_dir() else 0
    )

    for step in plan.steps:
        if verbose:
            sys.stdout.write(f"\n==> [{plan.name}] ({step.cwd}) $ {step.display_command()}\n")
            sys.stdout.flush()

        result = runner(step, verbose)
        last_exit_code = result.exit_code

        if step.parse_kind == "gradle_junit":
            counts = parse_junit_xml_dirs(bridge_junit_dirs(root))
        elif step.parse_kind == "flutter":
            counts = parse_flutter_test_output(result.output)
        elif step.parse_kind == "cargo":
            counts = parse_cargo_test_output(result.output)
        elif step.parse_kind == "unittest":
            counts = parse_unittest_output(result.output)
        elif step.parse_kind == "hosts":
            counts = parse_hosts_output(
                result.output,
                exit_code=result.exit_code,
                fallback_total=host_fallback_total,
            )

        if result.exit_code != 0:
            if not verbose:
                _print_failure_tail(plan.name, step, result.output)
            step_name = step.label or step.args[0]
            note = f"{step_name} exited with code {result.exit_code}"
            elapsed = time.monotonic() - started
            return SuiteResult(
                name=plan.name,
                status="FAILED",
                passed=counts.passed,
                failed=counts.failed,
                skipped=counts.skipped,
                duration_seconds=elapsed,
                command=plan.display_command(),
                exit_code=result.exit_code,
                note=note,
            )

    elapsed = time.monotonic() - started
    status = "FAILED" if counts.failed > 0 else "PASSED"
    if status == "FAILED" and not note:
        note = f"{counts.failed} test(s) failed"
    return SuiteResult(
        name=plan.name,
        status=status,
        passed=counts.passed,
        failed=counts.failed,
        skipped=counts.skipped,
        duration_seconds=elapsed,
        command=plan.display_command(),
        exit_code=last_exit_code,
        note=note,
    )


def format_duration(seconds: float) -> str:
    if seconds < 60.0:
        return f"{seconds:.2f}s"
    minutes, rem = divmod(seconds, 60.0)
    return f"{int(minutes)}m {rem:04.1f}s"


def format_catalog(
    suites: Sequence[str],
    *,
    root: Path = ROOT,
    system: str | None = None,
    python_executable: str | None = None,
) -> str:
    """Format the --list catalog of suites, tiers, descriptions, and resolved commands."""
    lines: list[str] = [
        "Apple Watch Android Test Stand Catalog",
        f"Suites: {', '.join(ALL_SUITES)}",
        f"Tiers:  {', '.join(TIERS)}",
        "",
    ]
    for suite in suites:
        lines.append(f"[{suite}] {SUITE_DESCRIPTIONS[suite]}")
        for tier in TIERS:
            plan = resolve_suite_plan(
                suite,
                tier,
                root=root,
                system=system,
                python_executable=python_executable,
            )
            if plan.skip_note:
                lines.append(f"  {tier:<4} : SKIPPED ({plan.skip_note})")
            else:
                lines.append(f"  {tier:<4} : {plan.display_command()}")
        lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def format_summary_table(results: Sequence[SuiteResult], total_duration: float) -> str:
    """Format an aligned summary table for all executed/skipped suites."""
    headers = ("Suite", "Status", "Passed", "Failed", "Skipped", "Duration")
    rows: list[tuple[str, str, str, str, str, str]] = [
        (
            r.name,
            r.status,
            str(r.passed),
            str(r.failed),
            str(r.skipped),
            format_duration(r.duration_seconds),
        )
        for r in results
    ]

    total_passed = sum(r.passed for r in results)
    total_failed = sum(r.failed for r in results)
    total_skipped = sum(r.skipped for r in results)
    overall_status = "FAILED" if any(r.status == "FAILED" for r in results) else "PASSED"
    if results and all(r.status == "SKIPPED" for r in results):
        overall_status = "SKIPPED"
    total_row = (
        "TOTAL",
        overall_status,
        str(total_passed),
        str(total_failed),
        str(total_skipped),
        format_duration(total_duration),
    )

    all_rows = [headers, *rows, total_row]
    widths = [max(len(row[i]) for row in all_rows) for i in range(len(headers))]
    right_align = {2, 3, 4, 5}

    def fmt_row(row: tuple[str, ...]) -> str:
        cells = [
            row[i].rjust(widths[i]) if i in right_align else row[i].ljust(widths[i])
            for i in range(len(headers))
        ]
        return "  ".join(cells)

    divider = "  ".join("-" * width for width in widths)
    lines = [fmt_row(headers), divider, *(fmt_row(row) for row in rows), divider, fmt_row(total_row)]

    notes = [(r.name, r.note) for r in results if r.note]
    if notes:
        lines.append("")
        lines.append("Notes:")
        for name, note in notes:
            lines.append(f"  - {name}: {note}")

    return "\n".join(lines) + "\n"


def build_json_report(
    results: Sequence[SuiteResult],
    *,
    tier: str,
    started_at: str,
    total_duration: float,
    git_rev: str,
) -> dict[str, object]:
    overall_passed = all(r.status != "FAILED" for r in results)
    return {
        "schema": SCHEMA_VERSION,
        "gitRev": git_rev,
        "tier": tier,
        "startedAt": started_at,
        "totalDurationSeconds": round(total_duration, 3),
        "passed": overall_passed,
        "suites": [r.to_dict() for r in results],
    }


def execute_stand(
    suites: Sequence[str],
    *,
    tier: str = "full",
    fail_fast: bool = False,
    verbose: bool = False,
    root: Path = ROOT,
    system: str | None = None,
    python_executable: str | None = None,
    runner: RunnerFn = default_command_runner,
) -> tuple[list[SuiteResult], float, str]:
    """Run selected suites for a tier, honoring --fail-fast, and return results + timing."""
    started_at = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    wall_start = time.monotonic()
    results: list[SuiteResult] = []
    aborted = False

    for suite in suites:
        plan = resolve_suite_plan(
            suite,
            tier,
            root=root,
            system=system,
            python_executable=python_executable,
        )
        if aborted:
            results.append(
                SuiteResult(
                    name=suite,
                    status="SKIPPED",
                    passed=0,
                    failed=0,
                    skipped=0,
                    duration_seconds=0.0,
                    command=plan.display_command(),
                    exit_code=None,
                    note="Aborted by --fail-fast",
                )
            )
            continue

        result = run_suite(plan, root=root, verbose=verbose, runner=runner)
        results.append(result)
        if fail_fast and result.status == "FAILED":
            aborted = True

    total_duration = time.monotonic() - wall_start
    return results, total_duration, started_at


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="test_stand.py",
        description="Unified Test Stand CLI across Bridge, Companion, Rust, Hosts, and Python tooling.",
    )
    parser.add_argument(
        "--suite",
        action="append",
        metavar="LIST",
        help="Comma-separated or repeatable suites from {all, bridge, companion, rust, hosts, tools} (default: all).",
    )
    parser.add_argument(
        "--tier",
        choices=TIERS,
        default="full",
        help="Execution tier: fast, full (default), or slow.",
    )
    parser.add_argument(
        "--list",
        action="store_true",
        help="Print configured suites, tiers, descriptions, and resolved commands, then exit 0.",
    )
    parser.add_argument(
        "--json",
        dest="json_path",
        type=Path,
        metavar="PATH",
        help="Write structured JSON test summary to PATH.",
    )
    parser.add_argument(
        "--fail-fast",
        action="store_true",
        help="Abort remaining suites immediately after the first failure.",
    )
    parser.add_argument(
        "--verbose",
        action="store_true",
        help="Stream subprocess stdout/stderr live instead of capturing and showing tail on failure.",
    )
    return parser


def main(
    argv: Sequence[str] | None = None,
    *,
    root: Path = ROOT,
    system: str | None = None,
    python_executable: str | None = None,
    runner: RunnerFn = default_command_runner,
) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        selected_suites = parse_suite_selection(args.suite)
    except ValueError as exc:
        parser.error(str(exc))

    if args.list:
        sys.stdout.write(
            format_catalog(
                selected_suites,
                root=root,
                system=system,
                python_executable=python_executable,
            )
        )
        return 0

    results, total_duration, started_at = execute_stand(
        selected_suites,
        tier=args.tier,
        fail_fast=args.fail_fast,
        verbose=args.verbose,
        root=root,
        system=system,
        python_executable=python_executable,
        runner=runner,
    )

    sys.stdout.write("\n" + format_summary_table(results, total_duration))
    sys.stdout.flush()

    report = build_json_report(
        results,
        tier=args.tier,
        started_at=started_at,
        total_duration=total_duration,
        git_rev=git_revision(root),
    )

    if args.json_path is not None:
        args.json_path.parent.mkdir(parents=True, exist_ok=True)
        args.json_path.write_text(
            json.dumps(report, indent=2) + "\n",
            encoding="utf-8",
        )

    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
