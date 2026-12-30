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
2. Prepare a JSON scenario matching `OracleScenarioInput` (see `ai-qa/examples/`):
   - Unknown properties are rejected (`FAIL_ON_UNKNOWN_PROPERTIES`).
   - Prefer composite keys `"<paymentRef>:<EVENT_TYPE>"` (e.g., `"PAY-100:CAPTURE"`) in `openCaseRefs` and `resolutions`; plain `paymentRef` works only when unambiguous.
   - Optional fields: `requestedApproverRole` (`FINANCE_ANALYST` | `FINANCE_APPROVER`), `previousBatchStatus`, `previousNetPayout` (for `APPROVED` retention vs rollback checks; `SETTLED` is rejected as immutable).
3. Run the Kotlin CLI from repository root (relative paths resolve from repo root; leading UTF-8 BOM is stripped automatically):
   - Linux/macOS (file): `./gradlew :framework:oracle:run --quiet --args="path/to/scenario.json"`
   - Windows PowerShell (file): `.\gradlew.bat :framework:oracle:run --quiet --args="path/to/scenario.json"`
   - Windows PowerShell (stdin): `Get-Content -Raw path/to/scenario.json | .\gradlew.bat :framework:oracle:run --quiet --args="-"`
4. Parse the JSON output contract:
   - Monetary values in `totals` and `items` are emitted as **plain JSON numbers** (`WRITE_BIGDECIMAL_AS_PLAIN`, no scientific notation like `1E+6`), with currency scale preserved on `totals` (`USD`/`EUR` scale `2`, `JPY` scale `0`).
   - `items[].delta` is normalized without trailing zeros (matching SUT `mismatch_details.delta`); compare numeric values with `BigDecimal.compareTo` (not raw string equality) against SUT `ItemResponse` string fields.
   - `control` exposes `payoutDecision`, `requiresDualControl` (`abs(netPayout) > highValueThreshold`), `canSelfApprove` (`!requiresDualControl`), and `approvalAllowed` (combines `requestedApproverRole` and dual-control actor check).
   - `expectedBatchStatus` is a typed `OracleBatchStatus` enum string (`NEEDS_REVIEW`, `READY_FOR_APPROVAL`, or retained `APPROVED`).
5. Compare `items`, `totals`, `control`, `hasUnresolvedItems`, and `expectedBatchStatus` against the actual API response and read-only PostgreSQL row state.
6. Report discrepancies as concrete expectations (`expected` vs `actual`) without silently weakening test assertions.
