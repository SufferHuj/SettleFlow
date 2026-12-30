#!/usr/bin/env python3
"""Generate a concise Markdown summary table from JUnit XML test results."""

from __future__ import annotations

import argparse
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--results-dir",
        type=Path,
        default=Path("test-suites/build/test-results/test"),
        help="Directory containing JUnit TEST-*.xml files",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help="Optional file path to append the Markdown summary (e.g. $GITHUB_STEP_SUMMARY)",
    )
    parser.add_argument(
        "--title",
        default="SettleFlow E2E Test Summary",
        help="Markdown heading title",
    )
    return parser.parse_args()


def build_summary(results_dir: Path, title: str) -> str:
    lines: list[str] = [f"### {title}", ""]
    if not results_dir.is_dir():
        lines.append(f"> No JUnit XML results directory found at `{results_dir}`.")
        return "\n".join(lines) + "\n"

    xml_files = sorted(results_dir.glob("TEST-*.xml"))
    if not xml_files:
        lines.append(f"> No `TEST-*.xml` files found in `{results_dir}`.")
        return "\n".join(lines) + "\n"

    total_tests = 0
    total_failed = 0
    total_errors = 0
    total_skipped = 0
    total_time = 0.0
    rows: list[str] = []
    failed_cases: list[str] = []

    for xml_file in xml_files:
        try:
            root = ET.parse(xml_file).getroot()
        except ET.ParseError as exc:
            rows.append(f"| `{xml_file.name}` | - | - | - | - | - | parse error |")
            failed_cases.append(f"`{xml_file.name}` (XML ParseError: {exc})")
            total_errors += 1
            continue

        suites = [root] if root.tag == "testsuite" else list(root.findall("testsuite"))
        for suite in suites:
            name = suite.attrib.get("name", xml_file.stem)
            short_name = name.rsplit(".", 1)[-1]
            tests = int(suite.attrib.get("tests", "0"))
            failures = int(suite.attrib.get("failures", "0"))
            errors = int(suite.attrib.get("errors", "0"))
            skipped = int(suite.attrib.get("skipped", "0"))
            duration = float(suite.attrib.get("time", "0.0"))
            passed = max(0, tests - failures - errors - skipped)

            total_tests += tests
            total_failed += failures
            total_errors += errors
            total_skipped += skipped
            total_time += duration

            rows.append(
                f"| `{short_name}` | {tests} | {passed} | {failures} | {errors} | {skipped} | {duration:.2f} |"
            )

            for testcase in suite.findall("testcase"):
                tc_class = testcase.attrib.get("classname", name).rsplit(".", 1)[-1]
                tc_name = testcase.attrib.get("name", "unknown")
                failure = testcase.find("failure")
                error = testcase.find("error")
                if failure is not None:
                    kind = failure.attrib.get("type", "Failure")
                    failed_cases.append(f"`{tc_class}#{tc_name}` (`{kind}`)")
                elif error is not None:
                    kind = error.attrib.get("type", "Error")
                    failed_cases.append(f"`{tc_class}#{tc_name}` (`{kind}`)")

    total_passed = max(0, total_tests - total_failed - total_errors - total_skipped)
    status = "PASSED" if (total_failed == 0 and total_errors == 0 and total_tests > 0) else "FAILED"
    lines.append(
        f"**Status:** `{status}` | **Tests:** {total_tests} | **Passed:** {total_passed} | "
        f"**Failed:** {total_failed} | **Errors:** {total_errors} | **Skipped:** {total_skipped} | "
        f"**Duration:** {total_time:.2f}s"
    )
    lines.append("")
    lines.append("| Suite | Tests | Passed | Failed | Errors | Skipped | Time (s) |")
    lines.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
    lines.extend(rows)
    lines.append(
        f"| **Total** | **{total_tests}** | **{total_passed}** | **{total_failed}** | "
        f"**{total_errors}** | **{total_skipped}** | **{total_time:.2f}** |"
    )

    if failed_cases:
        lines.append("")
        lines.append("#### Failed / Errored Tests")
        for item in failed_cases:
            lines.append(f"- {item}")

    return "\n".join(lines) + "\n"


def main() -> int:
    args = parse_args()
    markdown = build_summary(args.results_dir, args.title)
    sys.stdout.write(markdown)
    if args.output is not None:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("a", encoding="utf-8", newline="\n") as fh:
            fh.write(markdown)
            if not markdown.endswith("\n"):
                fh.write("\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
