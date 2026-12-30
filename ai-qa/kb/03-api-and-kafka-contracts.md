# REST API & Kafka Contracts

## REST Endpoints

- `GET /healthz` — health probe (`status`, `database`, `kafkaConfigured`).
- `GET /openapi.yaml` — OpenAPI 3.0.3 contract.
- `POST /api/v1/merchants` — create merchant (`interchangeBps` and `rollingReserveBps` in `0..10000`; `fixedFeeMinor >= 0`; `payoutThreshold >= 0`; `highValueThreshold >= 0`; duplicate `code` returns `409 MERCHANT_EXISTS`).
- `GET /api/v1/merchants` — paginated (`page >= 1`, default `1`; `pageSize` in `1..50`, default `20`).
- `GET|DELETE /api/v1/merchants/{merchantId}` (`404 MERCHANT_NOT_FOUND`).
- `GET /api/v1/batches` — paginated (`page >= 1`, `pageSize` in `1..50`); optional filters: `merchantId` (UUID), `status` (`INGESTING` | `GATE_FAILED` | `NEEDS_REVIEW` | `READY_FOR_APPROVAL` | `APPROVED` | `SETTLED`).
- `GET|DELETE /api/v1/batches/{batchId}` (`404 BATCH_NOT_FOUND`).
- `GET /api/v1/batches/{batchId}/items` — paginated (`page >= 1`, `pageSize` in `1..50`); optional filters: `matchStatus` (`MATCHED` | `AMOUNT_MISMATCH` | `TYPE_MISMATCH` | `ACQUIRER_ONLY` | `LEDGER_ONLY` | `ADJUSTED` | `WRITTEN_OFF`), `paymentRef`.
- `GET /api/v1/batches/{batchId}/items/{itemId}` (`404 ITEM_NOT_FOUND`).
- `POST /api/v1/batches/{batchId}/items/{itemId}/cases` (`X-Actor-Id`) → `201` (`reasonCode` non-blank, optional `notes`; `502 UPSTREAM_UNAVAILABLE` on upstream failure with DB rollback; `409 INVALID_BATCH_STATE` if `SETTLED`; `409 INVALID_ITEM_STATE` if `MATCHED`; `409 DUPLICATE_CASE` on duplicate `OPEN` case for `(itemId, reasonCode)`).
- `GET /api/v1/batches/{batchId}/cases` (`404 BATCH_NOT_FOUND`).
- `POST /api/v1/batches/{batchId}/items/{itemId}/resolve` (`X-Actor-Id`, `X-Actor-Role`: `FINANCE_ANALYST` | `FINANCE_APPROVER`) — body `action` (`ADJUST` | `WRITE_OFF`), `adjustedAmount` (required and `> 0` for `ADJUST`), optional `notes`. Rejects `SETTLED` batch (`409 INVALID_BATCH_STATE`) and `MATCHED` item (`409 INVALID_ITEM_STATE`). Closes `OPEN` cases on the item and updates `lastAdjustedBy`.
- `POST /api/v1/batches/{batchId}/approve` (`X-Actor-Id`, `X-Actor-Role: FINANCE_APPROVER`, `Idempotency-Key`):
  - Idempotency scope: `approve:{batchId}`.
  - Request hash: `sha256("{batchId}|{actorId}|{role}")`.
  - Replaying the same `Idempotency-Key` with the same hash returns the stored `200` `BatchResponse`; different hash returns `409 IDEMPOTENCY_CONFLICT`.
  - Requires `READY_FOR_APPROVAL` (`409 INVALID_BATCH_STATE`), `FINANCE_APPROVER` (`403 FORBIDDEN`), and 4-eyes compliance (`403 DUAL_CONTROL_VIOLATION` when `abs(netPayout) > highValueThreshold && lastAdjustedBy == actorId`).
- `POST /api/v1/batches/{batchId}/settle` (`X-Actor-Id`, `X-Actor-Role: FINANCE_APPROVER`) — requires `APPROVED` (`409 INVALID_BATCH_STATE`).
- `POST /api/v1/batches/{batchId}/exports` → `202` (`409 EXPORT_NOT_AVAILABLE` when batch is `INGESTING` or `GATE_FAILED`).
- `GET /api/v1/exports/{exportId}` (`404 EXPORT_NOT_FOUND`).
- `GET /api/v1/exports/{exportId}/download` — XLSX payload (`409 EXPORT_NOT_READY` when export status is not `READY` or payload is missing).
- `GET /api/v1/batches/{batchId}/summary.csv` — CSV summary (`409 EXPORT_NOT_AVAILABLE` when batch is `INGESTING` or `GATE_FAILED`).

## Headers & Roles

- `X-Actor-Id`: required non-blank actor identifier on case, resolve, approve, and settle endpoints.
- `X-Actor-Role`: valid values are `FINANCE_ANALYST` and `FINANCE_APPROVER` (unknown/missing returns `400 VALIDATION_ERROR`; wrong role on approve/settle returns `403 FORBIDDEN`).
- `Idempotency-Key`: required non-blank header on `approve`.

## Formatting Notes

- `BatchResponse` serializes monetary totals as fixed-scale decimal strings (e.g., `"1000.00"` for `USD`/`EUR`, `"10000"` for `JPY`).
- `ItemResponse` serializes `acquirerAmount`, `ledgerAmount`, `effectiveAmount`, and `mismatchDetails.delta` via `stripTrailingZeros().toPlainString()` (e.g., `"0.1"`).

## Error Codes

- `400 VALIDATION_ERROR` — invalid JSON, missing/invalid headers, UUIDs, enums, pagination, or `adjustedAmount <= 0`.
- `403 FORBIDDEN` — missing `FINANCE_APPROVER` role on approve/settle.
- `403 DUAL_CONTROL_VIOLATION` — adjuster attempts to approve a batch with `abs(netPayout) > highValueThreshold`.
- `404 MERCHANT_NOT_FOUND`, `404 BATCH_NOT_FOUND`, `404 ITEM_NOT_FOUND`, `404 EXPORT_NOT_FOUND`.
- `409 MERCHANT_EXISTS` — duplicate merchant `code`.
- `409 INVALID_BATCH_STATE` — illegal state transition or mutation on `SETTLED` batch.
- `409 INVALID_ITEM_STATE` — opening a case on or resolving a `MATCHED` item.
- `409 DUPLICATE_CASE` — open case already exists for `(itemId, reasonCode)`.
- `409 IDEMPOTENCY_CONFLICT` — `Idempotency-Key` reused with a different request hash.
- `409 EXPORT_NOT_AVAILABLE` — export/CSV requested while batch is `INGESTING` or `GATE_FAILED`.
- `409 EXPORT_NOT_READY` — download requested before export job reaches `READY`.
- `500 INTERNAL_ERROR` — unexpected server error.
- `502 UPSTREAM_UNAVAILABLE` — Case Tracker failure (transaction rolled back).

## Kafka Topics & Payload Schemas (JSON)

Consumer group uses manual `commitSync()` after processing each poll batch with `auto.offset.reset = earliest`. Malformed JSON or `IllegalArgumentException` payloads are logged and skipped; `SQLException` aborts without committing offsets. Events for unknown `merchantId` are ignored; events for `SETTLED` batches are ignored and audited in `batch_audit_log`.

### `settleflow.acquirer.clearing.v1` (`AcquirerClearingEvent`)

```json
{
  "batchKey": "batch-2026-01-15-m1",
  "merchantId": "00000000-0000-0000-0000-000000000001",
  "paymentRef": "PAY-100",
  "eventType": "CAPTURE",
  "amount": 1000.00,
  "currency": "USD",
  "occurredAt": "2026-01-15T10:15:30Z"
}
```

- `eventType`: `CAPTURE` | `REFUND` | `CHARGEBACK`
- `amount`: `BigDecimal > 0`
- `currency`: `USD` | `EUR` | `JPY`
- `occurredAt`: ISO-8601 `Instant` (UTC date defines `settlementDate` if the batch is created by this event)
- Deduplicated by `(batch_key, payment_ref, event_type)` (`ON CONFLICT DO NOTHING`).

### `settleflow.acquirer.batch-closed.v1` (`AcquirerBatchClosedEvent`)

```json
{
  "batchKey": "batch-2026-01-15-m1",
  "merchantId": "00000000-0000-0000-0000-000000000001",
  "settlementDate": "2026-01-15",
  "expectedEventCount": 3,
  "status": "SEALED"
}
```

- `settlementDate`: ISO-8601 `LocalDate` (`YYYY-MM-DD`)
- `expectedEventCount`: `Int`
- `status`: `"SEALED"` passes the gate when `receivedEventCount == expectedEventCount`; `"ABORTED"` or count mismatch transitions to `GATE_FAILED`.

### `settleflow.ledger.postings.v1` (`LedgerPostingEvent`)

```json
{
  "merchantId": "00000000-0000-0000-0000-000000000001",
  "paymentRef": "PAY-100",
  "postingType": "CAPTURE",
  "amount": 1000.00,
  "currency": "USD",
  "status": "POSTED",
  "updatedAt": "2026-01-15T10:16:00Z"
}
```

- `paymentRef`: unique across `ledger_posting`
- `postingType`: `CAPTURE` | `REFUND` | `CHARGEBACK`
- `amount`: `BigDecimal > 0`
- `currency`: `USD` | `EUR` | `JPY`
- `status`: `POSTED` | `REVERSED`
- `updatedAt`: ISO-8601 `Instant` (upserted only when `updatedAt >= existing.source_updated_at`)
