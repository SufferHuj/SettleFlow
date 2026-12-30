# REST API Contracts & Error Semantics

- `GET /healthz` — health probe (`status`, `database`, `kafkaConfigured`)
- `GET /openapi.yaml` — OpenAPI 3.0.3 contract
- `POST|GET /api/v1/merchants`, `GET|DELETE /api/v1/merchants/{merchantId}`
- `GET /api/v1/batches`, `GET|DELETE /api/v1/batches/{batchId}`
- `GET /api/v1/batches/{batchId}/items`, `GET /api/v1/batches/{batchId}/items/{itemId}`
- `POST /api/v1/batches/{batchId}/items/{itemId}/cases` (`X-Actor-Id`) → `201` (`502` on upstream failure, DB rolled back; `409` on duplicate OPEN case)
- `GET /api/v1/batches/{batchId}/cases`
- `POST /api/v1/batches/{batchId}/items/{itemId}/resolve` (`X-Actor-Id`, `X-Actor-Role`)
- `POST /api/v1/batches/{batchId}/approve` (`X-Actor-Id`, `X-Actor-Role: FINANCE_APPROVER`, `Idempotency-Key`)
- `POST /api/v1/batches/{batchId}/settle` (`X-Actor-Id`, `X-Actor-Role: FINANCE_APPROVER`)
- `POST /api/v1/batches/{batchId}/exports` → `202`, `GET /api/v1/exports/{exportId}`, `GET /api/v1/exports/{exportId}/download` (XLSX)
- `GET /api/v1/batches/{batchId}/summary.csv` (CSV)

Common error codes: `400 VALIDATION_ERROR`, `403 FORBIDDEN`, `403 DUAL_CONTROL_VIOLATION`, `404 *_NOT_FOUND`, `409 INVALID_BATCH_STATE`, `409 INVALID_ITEM_STATE`, `409 DUPLICATE_CASE`, `409 IDEMPOTENCY_CONFLICT`, `409 EXPORT_NOT_AVAILABLE`, `502 UPSTREAM_UNAVAILABLE`.
