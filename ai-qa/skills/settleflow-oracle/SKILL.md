---
name: settleflow-oracle
description: Calculate exact expected matching statuses, settlement totals, payout routing, and 4-eyes control decisions for SettleFlow scenarios by calling the deterministic Kotlin OracleCli instead of doing math mentally.
---

# SettleFlow Oracle Skill

Use this skill whenever designing test cases, checking expected amounts, or triaging a failing SettleFlow test run.

## Mandatory Rule

Never calculate `processingFees`, `rollingReserve`, `netPayout`, or `HALF_EVEN` rounding in prose. Always call the deterministic Kotlin oracle CLI and base assertions on its JSON output.

## Procedure

1. Read the relevant domain note under `ai-qa/kb/` (`01-domain-and-lifecycle.md`, `02-formulas-and-rounding.md`, `03-api-and-kafka-contracts.md`).
2. Prepare a JSON scenario matching `OracleScenarioInput` (see `ai-qa/examples/`).
3. Run the Kotlin CLI from repository root:
   - Linux/macOS: `./gradlew :framework:oracle:run --quiet --args="path/to/scenario.json"`
   - Windows: `.\gradlew.bat :framework:oracle:run --quiet --args="path/to/scenario.json"`
4. Compare the CLI's `items`, `totals`, `control`, and `expectedBatchStatus` against the actual API response and read-only PostgreSQL row state.
5. Report discrepancies as concrete expectations (`expected` vs `actual`) without silently weakening test assertions.
