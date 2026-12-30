#!/usr/bin/env bash
set -euo pipefail

# Scans Allure raw results or generated HTML reports for accidental secret leaks.
# Never prints matched secret values to stdout/stderr — only file:line and rule name.

TARGET_DIR=""
REPORT_MODE=0
REQUIRE_ENV=0

usage() {
  echo "Usage: $0 <target-dir> [--report-mode] [--require-env]" >&2
}

if [[ $# -eq 0 ]]; then
  usage
  exit 2
fi

TARGET_DIR="$1"
shift

while [[ $# -gt 0 ]]; do
  case "$1" in
    --report-mode)
      REPORT_MODE=1
      ;;
    --require-env)
      REQUIRE_ENV=1
      ;;
    *)
      echo "Error: unknown option '$1' (expected '--report-mode' or '--require-env')" >&2
      usage
      exit 2
      ;;
  esac
  shift
done

if [[ -z "${TARGET_DIR}" ]]; then
  usage
  exit 2
fi

if [[ ! -d "${TARGET_DIR}" ]]; then
  echo "Error: target directory not found: ${TARGET_DIR}" >&2
  exit 1
fi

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

PY_BIN="$(find_python)"
LEAKS=0
MISSING_ENV=0

TMP_GREP="$(mktemp)"
cleanup() {
  rm -f "${TMP_GREP}"
}
trap cleanup EXIT

report_hits() {
  local rule="$1"
  local hits="$2"
  if [[ -n "${hits}" ]]; then
    echo "SECRET LEAK DETECTED [${rule}]:" >&2
    printf '%s\n' "${hits}" | sed 's/^/  - /' >&2
    LEAKS=1
  fi
}

extract_locations_from_grep_z() {
  "${PY_BIN}" -c '
import sys

seen = set()
for raw in sys.stdin.buffer:
    if b"\x00" not in raw:
        continue
    path_b, rest_b = raw.split(b"\x00", 1)
    if b":" not in rest_b:
        continue
    lineno_b, _ = rest_b.split(b":", 1)
    lineno_s = lineno_b.decode("ascii", errors="replace").strip()
    if not lineno_s.isdigit():
        continue
    path_s = path_b.decode("utf-8", errors="replace")
    loc = f"{path_s}:{lineno_s}"
    if loc not in seen:
        seen.add(loc)
        print(loc)
' < "${TMP_GREP}"
}

run_grep_z() {
  local rc=0
  : > "${TMP_GREP}"
  LC_ALL=C grep "$@" > "${TMP_GREP}" || rc=$?
  if [[ "${rc}" -gt 1 ]]; then
    echo "Error: grep failed with exit code ${rc} while scanning ${TARGET_DIR}." >&2
    exit 2
  fi
}

scan_literal_value() {
  local rule="$1"
  local val="$2"
  if [[ -z "${val}" || "${#val}" -lt 4 ]]; then
    return 0
  fi
  run_grep_z -rnZFa -- "${val}" "${TARGET_DIR}"
  local hits
  hits="$(extract_locations_from_grep_z)"
  report_hits "${rule}" "${hits}"
}

scan_literal_env() {
  local var_name="$1"
  local val="${!var_name:-}"
  if [[ -z "${val}" || "${#val}" -lt 4 ]]; then
    if [[ "${REQUIRE_ENV}" -eq 1 ]]; then
      echo "Error: required env var ${var_name} is unset or shorter than 4 characters." >&2
      MISSING_ENV=1
    else
      echo "Warning: ${var_name} is unset or shorter than 4 characters; skipping literal password check." >&2
    fi
    return 0
  fi
  scan_literal_value "ENV:${var_name}" "${val}"
  local variants
  variants="$(
    "${PY_BIN}" -c '
import json, sys, urllib.parse
val = sys.argv[1]
seen = {val}
for alt in (urllib.parse.quote(val, safe=""), json.dumps(val)[1:-1]):
    if alt and len(alt) >= 4 and alt not in seen:
        seen.add(alt)
        print(alt)
' "${val}"
  )"
  local alt
  while IFS= read -r alt; do
    if [[ -n "${alt}" ]]; then
      scan_literal_value "ENV:${var_name}" "${alt}"
    fi
  done <<< "${variants}"
}

scan_regex() {
  local rule="$1"
  local pattern="$2"
  run_grep_z -rnZEa -- "${pattern}" "${TARGET_DIR}"
  local hits
  hits="$(extract_locations_from_grep_z)"
  report_hits "${rule}" "${hits}"
}

scan_regex_icase_filtered() {
  local rule="$1"
  local pattern="$2"
  local scan_path="$3"
  local min_len="$4"
  local strict_mode="$5"
  local mode_kind="$6"

  run_grep_z -rnZEia -- "${pattern}" "${scan_path}"
  if [[ ! -s "${TMP_GREP}" ]]; then
    return 0
  fi

  local hits
  hits="$(
    "${PY_BIN}" -c '
import re, sys, urllib.parse

min_len = int(sys.argv[1])
strict_mode = sys.argv[2] == "1"
mode_kind = sys.argv[3]

ALLOWED = {
    "[redacted]",
    "<redacted>",
    "redacted",
    "***",
}

TOKEN_PART = r"(<redacted>[^\s\"'\''\\,;})<>]*|\[redacted\][^\s\"'\''\\,;})<>]*|[^\s\"'\''\\,;})<>]+)"
BEARER_RE = re.compile(
    r"\bbearer(?:[ \t]|\\t|\\u0020|\\u0009)+" + TOKEN_PART,
    flags=re.IGNORECASE,
)
BEARER_STRICT_RE = re.compile(
    r"\bbearer(?:[ \t]|\\t|\\u0020|\\u0009)+([A-Za-z0-9._~+/=-]{12,})",
    flags=re.IGNORECASE,
)
BASIC_RE = re.compile(
    r"\bauthorization[\"'\'']?[ \t]*[:=][ \t]*[\"'\'']?basic(?:[ \t]|\\t|\\u0020|\\u0009)+" + TOKEN_PART,
    flags=re.IGNORECASE,
)
BASIC_STRICT_RE = re.compile(
    r"\bauthorization[\"'\'']?[ \t]*[:=][ \t]*[\"'\'']?basic(?:[ \t]|\\t|\\u0020|\\u0009)+([A-Za-z0-9+/=]{12,})",
    flags=re.IGNORECASE,
)
URL_CRED_RE = re.compile(
    r"\b[a-z][a-z0-9+.-]{1,15}://([^/\s:@\"'\''\\<>]+):([^/\s@\"'\''\\<>]+)@([^\s/\"'\''\\<>]+)",
    flags=re.IGNORECASE,
)

def is_redacted(raw_token: str) -> bool:
    token = raw_token.strip().strip("\"\x27,;)}")
    if not token.startswith("["):
        token = token.rstrip("]")
    if not token.startswith("<"):
        token = token.rstrip(">")
    decoded = urllib.parse.unquote(token)
    for candidate in (token, decoded):
        lowered = candidate.lower()
        if lowered in ALLOWED or re.fullmatch(r"\*+", candidate):
            return True
    return False

def has_hit(text: str) -> bool:
    if mode_kind == "bearer":
        rx = BEARER_STRICT_RE if strict_mode else BEARER_RE
        for m in rx.finditer(text):
            tok = m.group(1)
            if not is_redacted(tok) and len(tok.strip("\"\x27,;)}")) >= min_len:
                return True
        return False
    if mode_kind == "basic":
        rx = BASIC_STRICT_RE if strict_mode else BASIC_RE
        for m in rx.finditer(text):
            tok = m.group(1)
            if not is_redacted(tok) and len(tok.strip("\"\x27,;)}")) >= min_len:
                return True
        return False
    if mode_kind == "url_cred":
        for m in URL_CRED_RE.finditer(text):
            password = m.group(2)
            if password and not is_redacted(password):
                return True
        return False
    return False

seen = set()
for raw in sys.stdin.buffer:
    if b"\x00" not in raw:
        continue
    path_b, rest_b = raw.split(b"\x00", 1)
    if b":" not in rest_b:
        continue
    lineno_b, content_b = rest_b.split(b":", 1)
    lineno_s = lineno_b.decode("ascii", errors="replace").strip()
    if not lineno_s.isdigit():
        continue
    text = content_b.decode("utf-8", errors="replace")
    if has_hit(text):
        path_s = path_b.decode("utf-8", errors="replace")
        loc = f"{path_s}:{lineno_s}"
        if loc not in seen:
            seen.add(loc)
            print(loc)
' "${min_len}" "${strict_mode}" "${mode_kind}" < "${TMP_GREP}"
  )"
  report_hits "${rule}" "${hits}"
}

scan_archives() {
  local hits
  hits="$(
    "${PY_BIN}" -c '
import json, os, re, sys, urllib.parse, zipfile

root_dir = sys.argv[1]

MAX_DEPTH = 2
MAX_MEMBER_BYTES = 10 * 1024 * 1024
MAX_TOTAL_BYTES = 50 * 1024 * 1024
ARCHIVE_EXTS = (".xlsx", ".zip")

ALLOWED = {
    "[redacted]",
    "<redacted>",
    "redacted",
    "***",
}

env_literals = []
for var_name in ("POSTGRES_RO_PASSWORD", "POSTGRES_APP_PASSWORD"):
    val = os.environ.get(var_name, "")
    if val and len(val) >= 4:
        variants = {val}
        for alt in (urllib.parse.quote(val, safe=""), json.dumps(val)[1:-1]):
            if alt and len(alt) >= 4:
                variants.add(alt)
        env_literals.append((f"ENV:{var_name}", list(variants)))

TOKEN_RULES = [
    ("GITHUB_OAUTH_TOKEN", re.compile(r"gho_[A-Za-z0-9_]{16,}")),
    ("GITHUB_PAT", re.compile(r"ghp_[A-Za-z0-9_]{16,}")),
    ("GITHUB_APP_TOKEN", re.compile(r"ghs_[A-Za-z0-9_]{20,}")),
    ("GITHUB_FINE_GRAINED_PAT", re.compile(r"github_pat_[A-Za-z0-9_]{20,}")),
    ("GITLAB_PAT", re.compile(r"glpat-[A-Za-z0-9_-]{16,}")),
    ("PRIVATE_KEY_HEADER", re.compile(r"BEGIN\s+(?:[A-Z0-9]+\s+)*PRIVATE\s+KEY")),
]

TOKEN_PART = r"(<redacted>[^\s\"'\''\\,;})<>]*|\[redacted\][^\s\"'\''\\,;})<>]*|[^\s\"'\''\\,;})<>]+)"
BEARER_RE = re.compile(
    r"\bbearer(?:[ \t]|\\t|\\u0020|\\u0009)+" + TOKEN_PART,
    flags=re.IGNORECASE,
)
BASIC_RE = re.compile(
    r"\bauthorization[\"'\'']?[ \t]*[:=][ \t]*[\"'\'']?basic(?:[ \t]|\\t|\\u0020|\\u0009)+" + TOKEN_PART,
    flags=re.IGNORECASE,
)
URL_CRED_RE = re.compile(
    r"\b[a-z][a-z0-9+.-]{1,15}://([^/\s:@\"'\''\\<>]+):([^/\s@\"'\''\\<>]+)@([^\s/\"'\''\\<>]+)",
    flags=re.IGNORECASE,
)

def is_redacted(raw_token: str) -> bool:
    token = raw_token.strip().strip("\"\x27,;)}")
    if not token.startswith("["):
        token = token.rstrip("]")
    if not token.startswith("<"):
        token = token.rstrip(">")
    decoded = urllib.parse.unquote(token)
    for candidate in (token, decoded):
        lowered = candidate.lower()
        if lowered in ALLOWED or re.fullmatch(r"\*+", candidate):
            return True
    return False

findings = set()

def scan_bytes(label: str, data: bytes) -> None:
    text = data.decode("utf-8", errors="replace")
    for lineno, line in enumerate(text.splitlines(), start=1):
        for rule, variants in env_literals:
            if any(v in line for v in variants):
                findings.add((rule, f"{label}:{lineno}"))
        for rule, rx in TOKEN_RULES:
            if rx.search(line):
                findings.add((rule, f"{label}:{lineno}"))
        for m in BEARER_RE.finditer(line):
            tok = m.group(1)
            if not is_redacted(tok) and len(tok.strip("\"\x27,;)}")) >= 4:
                findings.add(("NON_REDACTED_BEARER_TOKEN", f"{label}:{lineno}"))
        for m in BASIC_RE.finditer(line):
            tok = m.group(1)
            if not is_redacted(tok) and len(tok.strip("\"\x27,;)}")) >= 4:
                findings.add(("BASIC_AUTH_HEADER", f"{label}:{lineno}"))
        for m in URL_CRED_RE.finditer(line):
            pw = m.group(2)
            if pw and not is_redacted(pw):
                findings.add(("URL_INLINE_CREDENTIALS", f"{label}:{lineno}"))

def scan_zip_obj(display_path: str, zf: zipfile.ZipFile, depth: int) -> None:
    total_read = 0
    for info in zf.infolist():
        if info.is_dir():
            continue
        if info.flag_bits & 0x1:
            print(f"Warning: skipping encrypted archive member: {display_path}!{info.filename}", file=sys.stderr)
            continue
        if info.file_size > MAX_MEMBER_BYTES or total_read + info.file_size > MAX_TOTAL_BYTES:
            print(f"Warning: skipping oversized archive member: {display_path}!{info.filename}", file=sys.stderr)
            continue
        member_label = f"{display_path}!{info.filename}"
        try:
            with zf.open(info, "r") as fh:
                payload = fh.read(MAX_MEMBER_BYTES + 1)
        except (zipfile.BadZipFile, RuntimeError, OSError, EOFError) as exc:
            print(f"Warning: skipping unreadable archive member {member_label}: {exc.__class__.__name__}", file=sys.stderr)
            continue
        if len(payload) > MAX_MEMBER_BYTES:
            print(f"Warning: skipping oversized archive member: {member_label}", file=sys.stderr)
            continue
        total_read += len(payload)
        if total_read > MAX_TOTAL_BYTES:
            print(f"Warning: stopping archive scan at size limit: {display_path}", file=sys.stderr)
            break
        if info.filename.lower().endswith(ARCHIVE_EXTS) and depth < MAX_DEPTH:
            import io
            try:
                with zipfile.ZipFile(io.BytesIO(payload), "r") as nested:
                    scan_zip_obj(member_label, nested, depth + 1)
            except (zipfile.BadZipFile, RuntimeError, OSError) as exc:
                print(f"Warning: skipping invalid nested archive {member_label}: {exc.__class__.__name__}", file=sys.stderr)
        else:
            scan_bytes(member_label, payload)

for dirpath, _, filenames in os.walk(root_dir):
    for fname in sorted(filenames):
        if not fname.lower().endswith(ARCHIVE_EXTS):
            continue
        full_path = os.path.join(dirpath, fname)
        try:
            with zipfile.ZipFile(full_path, "r") as zf:
                scan_zip_obj(full_path, zf, 1)
        except (zipfile.BadZipFile, RuntimeError, OSError) as exc:
            print(f"Warning: skipping invalid archive {full_path}: {exc.__class__.__name__}", file=sys.stderr)

for rule, loc in sorted(findings):
    print(f"{rule}\t{loc}")
' "${TARGET_DIR}"
  )"
  if [[ -n "${hits}" ]]; then
    local rule loc
    while IFS=$'\t' read -r rule loc; do
      if [[ -n "${rule}" && -n "${loc}" ]]; then
        report_hits "${rule}" "${loc}"
      fi
    done <<< "${hits}"
  fi
}

# 1. Exact literal values (+ URL/JSON-escaped variants) of configured database passwords
scan_literal_env "POSTGRES_RO_PASSWORD"
scan_literal_env "POSTGRES_APP_PASSWORD"

if [[ "${MISSING_ENV}" -ne 0 ]]; then
  echo "Secret-leak scan aborted: missing required environment variable(s) (--require-env)." >&2
  exit 2
fi

# 2. Common token and private-key signatures
scan_regex "GITHUB_OAUTH_TOKEN" 'gho_[A-Za-z0-9_]{16,}'
scan_regex "GITHUB_PAT" 'ghp_[A-Za-z0-9_]{16,}'
scan_regex "GITHUB_APP_TOKEN" 'ghs_[A-Za-z0-9_]{20,}'
scan_regex "GITHUB_FINE_GRAINED_PAT" 'github_pat_[A-Za-z0-9_]{20,}'
scan_regex "GITLAB_PAT" 'glpat-[A-Za-z0-9_-]{16,}'
scan_regex "PRIVATE_KEY_HEADER" 'BEGIN[[:space:]]+([A-Z0-9]+[[:space:]]+)*PRIVATE[[:space:]]+KEY'

# 3. Non-redacted Bearer tokens, Basic auth headers, and inline URL credentials
BEARER_GREP_PATTERN='[Bb][Ee][Aa][Rr][Ee][Rr]([[:space:]]|\\t|\\u0020|\\u0009)+'
BASIC_GREP_PATTERN='[Aa][Uu][Tt][Hh][Oo][Rr][Ii][Zz][Aa][Tt][Ii][Oo][Nn]["'\'']?[[:space:]]*[:=][[:space:]]*["'\'']?[Bb][Aa][Ss][Ii][Cc]([[:space:]]|\\t|\\u0020|\\u0009)+'
URL_CRED_GREP_PATTERN='[A-Za-z][A-Za-z0-9+.-]{1,15}://[^/[:space:]:@"'\''\\<>]+:[^/[:space:]@"'\''\\<>]+@'

if [[ "${REPORT_MODE}" -eq 1 ]]; then
  if [[ -d "${TARGET_DIR}/data" ]]; then
    scan_regex_icase_filtered "NON_REDACTED_BEARER_TOKEN" "${BEARER_GREP_PATTERN}" "${TARGET_DIR}/data" 4 0 "bearer"
    scan_regex_icase_filtered "BASIC_AUTH_HEADER" "${BASIC_GREP_PATTERN}" "${TARGET_DIR}/data" 4 0 "basic"
  fi
  scan_regex_icase_filtered "NON_REDACTED_BEARER_TOKEN" "${BEARER_GREP_PATTERN}" "${TARGET_DIR}" 12 1 "bearer"
  scan_regex_icase_filtered "BASIC_AUTH_HEADER" "${BASIC_GREP_PATTERN}" "${TARGET_DIR}" 12 1 "basic"
else
  scan_regex_icase_filtered "NON_REDACTED_BEARER_TOKEN" "${BEARER_GREP_PATTERN}" "${TARGET_DIR}" 4 0 "bearer"
  scan_regex_icase_filtered "BASIC_AUTH_HEADER" "${BASIC_GREP_PATTERN}" "${TARGET_DIR}" 4 0 "basic"
fi
scan_regex_icase_filtered "URL_INLINE_CREDENTIALS" "${URL_CRED_GREP_PATTERN}" "${TARGET_DIR}" 1 0 "url_cred"

# 4. Compressed .xlsx / .zip attachments
scan_archives

if [[ "${LEAKS}" -ne 0 ]]; then
  echo "Secret-leak scan FAILED for ${TARGET_DIR}." >&2
  exit 1
fi

echo "Secret-leak scan passed: 0 findings in ${TARGET_DIR}."
