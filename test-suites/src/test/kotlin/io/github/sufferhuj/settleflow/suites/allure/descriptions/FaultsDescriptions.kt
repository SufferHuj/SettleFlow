package io.github.sufferhuj.settleflow.suites.allure.descriptions

data object FaultsDescriptions {
    const val CASE_TRACKER_SUCCESS = """
### Purpose
Verify `POST /cases` calls WireMock `POST /external/cases` with expected payload and stores `externalCaseId` in DB.

### Preconditions
WireMock default case-tracker mapping is active; isolated merchant and batch item exist.

### Cleanup
FixtureScope removes any added WireMock stubs and deletes the created merchant.
"""

    const val UPSTREAM_FAILURE_ROLLBACK = """
### Purpose
Verify WireMock `502`/`503`/timeout returns upstream failure and rolls back PostgreSQL (`0` rows in `discrepancy_case`).

### Preconditions
Scoped WireMock stub targets the test's unique `batchKey`/`paymentRef` so parallel tests remain isolated.

### Cleanup
FixtureScope deletes the scoped WireMock stub and removes the created merchant.
"""

    const val RECOVERY_AFTER_FAULT = """
### Purpose
Verify opening a discrepancy case succeeds and persists exactly one DB row after removing the transient WireMock fault.

### Preconditions
A prior fault stub was triggered and then removed via `WireMockAdminClient.deleteStub`.

### Cleanup
FixtureScope deletes remaining stubs (if any) and removes the created merchant.
"""
}
