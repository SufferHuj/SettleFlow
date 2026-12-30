package io.github.sufferhuj.settleflow.suites.allure.descriptions

data object KafkaDescriptions {
    const val OUT_OF_ORDER_GATE = """
### Purpose
Verify `AcquirerBatchClosedEvent(SEALED)` arriving before clearing events reconciles cleanly once expected events arrive.

### Preconditions
Isolated merchant exists; Kafka producer and RO PostgreSQL queries are reachable.

### Cleanup
FixtureScope deletes the created merchant (cascading batches, items, and events where configured).
"""

    const val GATE_FAILURE_RECOVERY = """
### Purpose
Verify incomplete event count or `ABORTED` transitions the batch to `GATE_FAILED` and a valid re-seal recovers it.

### Preconditions
Isolated merchant exists and Kafka topics are ready.

### Cleanup
FixtureScope deletes the created merchant.
"""

    const val FIVE_MATCH_OUTCOMES = """
### Purpose
Verify all five match classes (`MATCHED`, `AMOUNT_MISMATCH`, `TYPE_MISMATCH`, `ACQUIRER_ONLY`, `LEDGER_ONLY`) and JSONB.

### Preconditions
Isolated merchant (including `USD` 0.01 and `JPY` 1 minor-unit boundaries) is created.

### Cleanup
FixtureScope deletes the created merchant.
"""

    const val DEDUP_AND_UPSERT = """
### Purpose
Verify duplicate clearing messages deduplicate 1:1 and ledger postings apply latest `updatedAt` precedence.

### Preconditions
Isolated merchant exists; Kafka producer and RO database pool are reachable.

### Cleanup
FixtureScope deletes the created merchant.
"""

    const val SETTLED_IMMUTABILITY = """
### Purpose
Verify late Kafka events targeting a `SETTLED` batch leave financial totals unchanged and append to `batch_audit_log`.

### Preconditions
Isolated merchant with a batch transitioned through approval to terminal `SETTLED` status.

### Cleanup
FixtureScope deletes the created merchant.
"""
}
