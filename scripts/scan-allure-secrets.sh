#!/usr/bin/env bash
set -euo pipefail

# Scans Allure raw results or generated HTML reports for accidental secret leaks.
# Never prints matched secret values to stdout/stderr — only file:line and rule name.

TARGET_DIR="${1:-}"
MODE="${2:-results}"

if [[ -z "${TARGET_DIR}" ]]; then
  echo "Usage: $0 <target-dir> [--report-mode]" >&2
  exit 2
fi

if [[ ! -d "${TARGET_DIR}" ]]; then
  echo "Error: target directory not found: ${TARGET_DIR}" >&2
  exit 1
fi

REPORT_MODE=0
if [[ "${MODE}" == "--report-mode" ]]; then
  REPORT_MODE=1
elif [[ "${MODE}" != "results" ]]; then
  echo "Error: unknown option '${MODE}' (expected '--report-mode')" >&2
  exit 2
fi

LEAKS=0

report_hits() {
  local rule="$1"
  local hits="$2"
  if [[ -n "${hits}" ]]; then
    echo "SECRET LEAK DETECTED [${rule}]:" >&2
    printf '%s\n' "${hits}" | sed 's/^/  - /' >&2
    LEAKS=1
  fi
}

scan_literal_env() {
  local var_name="$1"
  local val="${!var_name:-}"
  if [[ -z "${val}" || "${#val}" -lt 4 ]]; then
    return 0
  fi
  local hits
  hits="$(grep -rnFa -- "${val}" "${TARGET_DIR}" 2>/dev/null | sed -E 's/^(.+:[0-9]+):.*/\1/' || true)"
  report_hits "ENV:${var_name}" "${hits}"
}

scan_regex() {
  local rule="$1"
  local pattern="$2"
  local hits
  hits="$(grep -rnEa -- "${pattern}" "${TARGET_DIR}" 2>/dev/null | sed -E 's/^(.+:[0-9]+):.*/\1/' || true)"
  report_hits "${rule}" "${hits}"
}

# 1. Exact literal values of configured database passwords
scan_literal_env "POSTGRES_RO_PASSWORD"
scan_literal_env "POSTGRES_APP_PASSWORD"

# 2. Common token and private-key signatures
scan_regex "GITHUB_OAUTH_TOKEN" 'gho_[A-Za-z0-9_]{16,}'
scan_regex "GITHUB_PAT" 'ghp_[A-Za-z0-9_]{16,}'
scan_regex "GITLAB_PAT" 'glpat-[A-Za-z0-9_-]{16,}'
scan_regex "PRIVATE_KEY_HEADER" 'BEGIN[[:space:]]+([A-Z0-9]+[[:space:]]+)*PRIVATE[[:space:]]+KEY'

find_python() {
  local candidate
  for candidate in python3 python; do
    if command -v "${candidate}" >/dev/null 2>&1 && "${candidate}" -c 'pass' >/dev/null 2>&1; then
      printf '%s\n' "${candidate}"
      return 0
    fi
  done
  echo "Error: working python3/python interpreter not found." >&2
  return 1
}

# 3. Non-redacted Bearer tokens (never print token content)
scan_bearer() {
  local scan_path="$1"
  local pattern="$2"
  local matches
  local bad_locations
  local py_bin
  matches="$(grep -rnEoa -- "${pattern}" "${scan_path}" 2>/dev/null || true)"
  if [[ -z "${matches}" ]]; then
    return 0
  fi
  py_bin="$(find_python)"
  bad_locations="$(
    printf '%s\n' "${matches}" | "${py_bin}" -c '
import re, sys

allowed = {
    "[redacted]",
    "<redacted>",
    "redacted",
    "***",
}
seen = []
for raw in sys.stdin:
    line = raw.rstrip("\r\n")
    if not line:
        continue
    # format: <file>:<lineno>:Bearer <token>
    m_line = re.match(r"^(.+):(\d+):(Bearer\s+.+)$", line, flags=re.IGNORECASE)
    if not m_line:
        continue
    file_path, lineno, match = m_line.group(1), m_line.group(2), m_line.group(3)
    m = re.match(r"^Bearer\s+(.+)$", match, flags=re.IGNORECASE)
    if not m:
        continue
    token = m.group(1).strip().strip("\"\x27,;)}")
    if not token.startswith("["):
        token = token.rstrip("]")
    lowered = token.lower()
    if lowered in allowed or re.fullmatch(r"\*+", token):
        continue
    if len(token) < 4:
        continue
    loc = f"{file_path}:{lineno}"
    if loc not in seen:
        seen.append(loc)
for loc in seen:
    print(loc)
'
  )"
  report_hits "NON_REDACTED_BEARER_TOKEN" "${bad_locations}"
}

if [[ "${REPORT_MODE}" -eq 1 ]]; then
  if [[ -d "${TARGET_DIR}/data" ]]; then
    scan_bearer "${TARGET_DIR}/data" 'Bearer[[:space:]]+[^"'"'"'[:space:],;}]+'
  fi
  scan_bearer "${TARGET_DIR}" 'Bearer[[:space:]]+[A-Za-z0-9._~+/=-]{12,}'
else
  scan_bearer "${TARGET_DIR}" 'Bearer[[:space:]]+[^"'"'"'[:space:],;}]+'
fi

if [[ "${LEAKS}" -ne 0 ]]; then
  echo "Secret-leak scan FAILED for ${TARGET_DIR}." >&2
  exit 1
fi

echo "Secret-leak scan passed: 0 findings in ${TARGET_DIR}."
