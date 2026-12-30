package io.github.sufferhuj.settleflow.suites.allure.descriptions

data object ApiDescriptions {
    const val MERCHANT_CRUD = """
### Purpose
Verify merchant create, get-by-id, list, duplicate-code conflict (`409`), and delete lifecycle via REST API and RO DB.

### Preconditions
`settleflow-service` and read-only PostgreSQL pool are reachable.

### Cleanup
FixtureScope deletes all created merchants in LIFO order.
"""

    const val PAGINATION_AND_FILTERING = """
### Purpose
Verify pagination boundaries (`pageSize` 1..50, invalid 0/51 -> `400`) and filtering on merchants, batches, and items.

### Preconditions
Isolated merchant and batch fixtures exist for deterministic filtering assertions.

### Cleanup
FixtureScope deletes created merchants and associated records.
"""

    const val OPENAPI_CONTRACT = """
### Purpose
Validate live HTTP exchanges (request headers, query params, status, Content-Type, JSON/YAML/CSV) against OpenAPI 3.0.3.

### Preconditions
OpenAPI schema is loaded from `GET /openapi.yaml` and cached via `OpenApiContractValidator`.

### Cleanup
FixtureScope deletes created test merchants.
"""

    const val RBAC_AND_DUAL_CONTROL = """
### Purpose
Verify missing/invalid actor headers, `FINANCE_ANALYST` approval rejection (`403`), and high-value self-approval block.

### Preconditions
Isolated merchant with a known `highValueThreshold` and reconciled batch ready for approval.

### Cleanup
FixtureScope deletes created merchants and associated batches.
"""

    const val IDEMPOTENCY_AND_ERRORS = """
### Purpose
Verify `Idempotency-Key` replays return consistent approved batch state and invalid IDs/transitions return 400/404/409.

### Preconditions
Isolated merchant and batch fixture in the target lifecycle state.

### Cleanup
FixtureScope deletes created merchants and associated batches.
"""
}
