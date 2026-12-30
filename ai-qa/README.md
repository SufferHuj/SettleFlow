# SettleFlow Clean-Room AI-QA Plugin (`ai-qa/`)

This directory provides **Level 2** of the two-level oracle architecture: a clean-room knowledge base and agent skill that lets AI coding/QA assistants (Claude Code, Codex, Antigravity) design tests and triage failures **without hallucinating money math or reconciliation statuses**.

Instead of computing totals in natural language, the skill instructs the agent to invoke the deterministic Kotlin **`OracleCli`** (`:framework:oracle:run`).

## Structure

```text
ai-qa/
├── kb/
│   ├── 01-domain-and-lifecycle.md     # Entities, Kafka topics, gate & state machine
│   ├── 02-formulas-and-rounding.md    # BigDecimal formulas, currencies, HALF_EVEN, 4-eyes
│   └── 03-api-and-kafka-contracts.md  # REST endpoints, headers, error codes, Kafka schemas
├── skills/
│   └── settleflow-oracle/
│       └── SKILL.md                   # Reusable AI-QA procedure calling OracleCli
└── examples/
    ├── mixed-batch-usd.json           # USD mixed batch + ADJUST + 4-eyes block
    ├── jpy-rounding.json              # JPY scale-0 .5 HALF_EVEN ties (375.5 -> 376, 10644.5 -> 10644)
    ├── dispute-recalc.json            # EUR ADJUST + WRITE_OFF + distinct high-value approver
    └── open-case-and-debit.json       # Composite key openCaseRefs + DEBIT_REQUIRED + NEEDS_REVIEW
```

## Run the Oracle CLI Directly

From the repository root:

```bash
./gradlew :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
```

On Windows PowerShell:

```powershell
.\gradlew.bat :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
```

Piped stdin (use `-` or omit args):

```powershell
Get-Content -Raw ai-qa/examples/mixed-batch-usd.json | .\gradlew.bat :framework:oracle:run --quiet --args="-"
```

The CLI strips a leading UTF-8 BOM (`\uFEFF`), rejects unknown JSON properties (`FAIL_ON_UNKNOWN_PROPERTIES`), and prints deterministic JSON expectations (`items`, `totals`, `control`, `hasUnresolvedItems`, `expectedBatchStatus`). Monetary values are emitted as **plain JSON numbers** (`WRITE_BIGDECIMAL_AS_PLAIN`, no scientific notation, currency scale preserved on `totals`; `delta` omits trailing zeros).

## Exit Codes

- `0` — scenario evaluated successfully; JSON written to stdout.
- `1` — file read error, malformed/unknown-field JSON, or invalid domain scenario (e.g., resolving a `MATCHED` item, `adjustedAmount <= 0`, ambiguous/unknown key, or `SETTLED` batch).
- `2` — invalid CLI arguments (more than 1 arg, invalid path syntax, or empty stdin).
