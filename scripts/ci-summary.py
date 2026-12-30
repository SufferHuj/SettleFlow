#!/usr/bin/env python3
"""Generate a concise Markdown summary table from JUnit XML test results."""

from __future__ import annotations

import argparse
import math
from pathlib import Path
import re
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
        type=str,
        default=None,
        help="Optional file path to append the Markdown summary (e.g. $GITHUB_STEP_SUMMARY)",
    )
    parser.add_argument(
        "--title",
        default="SettleFlow E2E Test Summary",
        help="Markdown heading title",
    )
    return parser.parse_args()


def _collapse_ws(value: object) -> str:
    return (
        str(value)
        .replace("\r\n", " ")
        .replace("\r", " ")
        .replace("\n", " ")
        .replace("\t", " ")
    )


def _md_code(value: object, *, in_table: bool = False) -> str:
    text = _collapse_ws(value)
    if in_table:
        text = text.replace("|", "\\|")
    longest = max((len(m.group(0)) for m in re.finditer(r"`+", text)), default=0)
    fence = "`" * (longest + 1)
    if not text:
        return f"{fence} {fence}"
    if text.startswith(("`", " ")) or text.endswith(("`", " ")):
        return f"{fence} {text} {fence}"
    return f"{fence}{text}{fence}"


def _parse_int(raw: str | None) -> int:
    if raw is None:
        return 0
    cleaned = raw.strip().replace(",", "").replace(" ", "").replace("\u00a0", "")
    if not cleaned:
        return 0
    try:
        return int(cleaned)
    except ValueError:
        try:
            value = float(cleaned)
            return int(value) if math.isfinite(value) else 0
        except ValueError:
            return 0


def _parse_float(raw: str | None) -> float:
    if raw is None:
        return 0.0
    cleaned = raw.strip().replace(" ", "").replace("\u00a0", "")
    if not cleaned:
        return 0.0
    if "," in cleaned and "." in cleaned:
        if cleaned.rfind(",") > cleaned.rfind("."):
            cleaned = cleaned.replace(".", "").replace(",", ".")
        else:
            cleaned = cleaned.replace(",", "")
    elif "," in cleaned:
        if cleaned.count(",") == 1:
            cleaned = cleaned.replace(",", ".")
        else:
            cleaned = cleaned.replace(",", "")
    try:
        value = float(cleaned)
        return value if math.isfinite(value) else 0.0
    except ValueError:
        return 0.0


def build_summary(results_dir: Path, title: str) -> str:
    lines: list[str] = [f"### {_collapse_ws(title)}", ""]
    if not results_dir.is_dir():
        lines.append(f"> No JUnit XML results directory found at {_md_code(results_dir)}.")
        return "\n".join(lines) + "\n"

    xml_files = sorted(results_dir.glob("TEST-*.xml"))
    if not xml_files:
        lines.append(f"> No `TEST-*.xml` files found in {_md_code(results_dir)}.")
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
            rows.append(
                f"| {_md_code(xml_file.name, in_table=True)} | - | - | - | - | - | parse error |"
            )
            failed_cases.append(
                f"{_md_code(xml_file.name)} ({_md_code(f'XML ParseError: {exc}')})"
            )
            total_errors += 1
            continue

        suites = [root] if root.tag == "testsuite" else list(root.findall("testsuite"))
        for suite in suites:
            name = (suite.attrib.get("name") or "").strip() or xml_file.stem
            short_name = name.rsplit(".", 1)[-1] or xml_file.stem
            tests = _parse_int(suite.attrib.get("tests"))
            failures = _parse_int(suite.attrib.get("failures"))
            errors = _parse_int(suite.attrib.get("errors"))
            skipped = _parse_int(suite.attrib.get("skipped"))
            duration = _parse_float(suite.attrib.get("time"))
            passed = max(0, tests - failures - errors - skipped)

            total_tests += tests
            total_failed += failures
            total_errors += errors
            total_skipped += skipped
            total_time += duration

            rows.append(
                f"| {_md_code(short_name, in_table=True)} | {tests} | {passed} | "
                f"{failures} | {errors} | {skipped} | {duration:.2f} |"
            )

            for testcase in suite.findall("testcase"):
                tc_class_raw = (testcase.attrib.get("classname") or "").strip() or name
                tc_class = tc_class_raw.rsplit(".", 1)[-1] or short_name
                tc_name = (testcase.attrib.get("name") or "").strip() or "unknown"
                case_label = _md_code(f"{tc_class}#{tc_name}")
                for failure in testcase.findall("failure"):
                    kind = (failure.attrib.get("type") or "").strip() or "Failure"
                    failed_cases.append(f"{case_label} ({_md_code(kind)})")
                for error in testcase.findall("error"):
                    kind = (error.attrib.get("type") or "").strip() or "Error"
                    failed_cases.append(f"{case_label} ({_md_code(kind)})")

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
    output_arg = args.output.strip() if args.output is not None else ""
    if output_arg:
        output_path = Path(output_arg)
        output_path.parent.mkdir(parents=True, exist_ok=True)
        with output_path.open("a", encoding="utf-8", newline="\n") as fh:
            fh.write(markdown)
            if not markdown.endswith("\n"):
                fh.write("\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
