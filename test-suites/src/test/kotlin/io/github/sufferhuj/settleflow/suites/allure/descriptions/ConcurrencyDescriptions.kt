package io.github.sufferhuj.settleflow.suites.allure.descriptions

data object ConcurrencyDescriptions {
    const val CONCURRENT_CASE_CREATION = """
### Purpose
Fire synchronized coroutine barrier requests to `POST /cases` on one item; expect 1 `201`, rest `409`, and 1 DB row.

### Preconditions
Isolated merchant and reconciled batch item eligible for opening a discrepancy case.

### Cleanup
FixtureScope deletes the created merchant.
"""

    const val DUPLICATE_KAFKA_STORM = """
### Purpose
Publish a concurrent burst of identical clearing events; verify Kafka deduplication yields exact counts and totals.

### Preconditions
Isolated merchant exists; shared idempotent Kafka producer and RO PostgreSQL pool are ready.

### Cleanup
FixtureScope deletes the created merchant.
"""

    const val CONCURRENT_APPROVAL_RACE = """
### Purpose
Fire synchronized `POST /approve` calls with same/distinct `Idempotency-Key` values; verify 1 audit transition and totals.

### Preconditions
Isolated merchant and `READY_FOR_APPROVAL` batch exist.

### Cleanup
FixtureScope deletes the created merchant.
"""
}
