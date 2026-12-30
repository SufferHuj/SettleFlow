package io.github.sufferhuj.settleflow.suites.allure.descriptions

data object SettlementDescriptions {
    const val MULTI_CURRENCY_ORACLE = """
### Purpose
Cross-check API, PostgreSQL (`jOOQ`), and `SettleFlowOracle` across `USD`, `EUR` (2dp), and `JPY` (0dp) `HALF_EVEN` math.

### Preconditions
Isolated merchants configured with test interchange, fixed fee, rolling reserve, and payout threshold parameters.

### Cleanup
FixtureScope deletes all created merchants.
"""

    const val PAYOUT_DECISIONS = """
### Purpose
Verify `PAYOUT_SCHEDULED`, `CARRIED_FORWARD`, and `DEBIT_REQUIRED` boundaries including exact threshold equality.

### Preconditions
Isolated merchants configured with deterministic threshold values and reconciled batches.

### Cleanup
FixtureScope deletes all created merchants.
"""

    const val DISPUTE_RECALCULATION = """
### Purpose
Verify opening a case excludes items from totals, resolving via `ADJUST`/`WRITE_OFF` or Kafka recalculates net payout.

### Preconditions
Isolated merchant and batch with discrepant or matched items eligible for investigation cases.

### Cleanup
FixtureScope deletes created merchants and any WireMock stubs registered during the test.
"""

    const val EXPORTS_XLSX_AND_CSV = """
### Purpose
Verify async XLSX export (`202` -> poll -> download, Apache POI) and sync CSV summary match `SettleFlowOracle`.

### Preconditions
Reconciled or settled batch exists in a state allowed for export (`!= INGESTING / GATE_FAILED`).

### Cleanup
FixtureScope deletes the created merchant.
"""
}
