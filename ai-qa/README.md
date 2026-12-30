# SettleFlow Clean-Room AI-QA Plugin (`ai-qa/`)

This directory provides **Level 2** of the two-level oracle architecture: a clean-room knowledge base and agent skill that lets AI coding/QA assistants (Claude Code, Codex, Antigravity) design tests and triage failures **without hallucinating money math or reconciliation statuses**.

Instead of computing totals in natural language, the skill instructs the agent to invoke the deterministic Kotlin **`OracleCli`** (`:framework:oracle:run`).

## Structure

```text
ai-qa/
├── kb/
│   ├── 01-domain-and-lifecycle.md     # Entities, Kafka topics, gate & state machine
│   ├── 02-formulas-and-rounding.md    # BigDecimal formulas, currencies, HALF_EVEN, 4-eyes
│   └── 03-api-and-kafka-contracts.md  # REST endpoints, headers, error codes, idempotency
├── skills/
│   └── settleflow-oracle/
│       └── SKILL.md                   # Reusable AI-QA procedure calling OracleCli
└── examples/
    ├── mixed-batch-usd.json
    ├── jpy-rounding.json
    └── dispute-recalc.json
```

## Run the Oracle CLI Directly

```bash
./gradlew :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
```

On Windows PowerShell:

```powershell
.\gradlew.bat :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
```

The CLI reads a JSON scenario from the file argument (or stdin when `-` is passed) and emits deterministic JSON expectations (`items`, `totals`, `control`, `expectedBatchStatus`).
