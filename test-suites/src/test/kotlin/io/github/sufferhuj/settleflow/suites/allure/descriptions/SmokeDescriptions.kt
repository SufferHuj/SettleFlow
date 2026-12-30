package io.github.sufferhuj.settleflow.suites.allure.descriptions

data object SmokeDescriptions {
    const val HEALTH_CHECK = """
### Purpose
Verify `GET /healthz` returns HTTP 200 with healthy database status and configured Kafka connectivity.

### Preconditions
Docker Compose stack (`settleflow-service`, PostgreSQL, Kafka, WireMock) is running and healthy.

### Cleanup
None (read-only probe).
"""

    const val OPENAPI_SPEC = """
### Purpose
Verify `GET /openapi.yaml` returns a valid OpenAPI 3.0.3 YAML document parsable by the contract validator.

### Preconditions
`settleflow-service` is reachable over HTTP.

### Cleanup
None (read-only probe).
"""

    const val INFRA_DEPENDENCIES = """
### Purpose
Verify Kafka broker metadata readiness and WireMock Admin API `/__admin/health` responsiveness.

### Preconditions
Kafka KRaft broker and WireMock container are started and reachable on configured ports.

### Cleanup
None (read-only probes).
"""

    const val RO_DB_GUARD = """
### Purpose
Verify PostgreSQL role `settleflow_ro` rejects mutating SQL (`INSERT`, `CREATE TABLE`) with SQLSTATE `25006` or `42501`.

### Preconditions
`ReadOnlyDatabase` connects using the `settleflow_ro` SELECT-only role with `default_transaction_read_only = on`.

### Cleanup
Transaction is rolled back unconditionally; no rows or schema objects are mutated.
"""
}
