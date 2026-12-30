# SettleFlow Domain & Lifecycle

SettleFlow is a clean-room merchant acquiring clearing, reconciliation, and settlement service.

## Core Entities

- **Merchant**: currency (`USD`, `EUR`, `JPY`), `interchangeBps`, `fixedFeeMinor`, `rollingReserveBps`, `payoutThreshold`, `highValueThreshold`.
- **Settlement Batch**: daily clearing window keyed by `batchKey` with states:
  `INGESTING` → `GATE_FAILED` (recoverable) | `NEEDS_REVIEW` | `READY_FOR_APPROVAL` → `APPROVED` → `SETTLED` (terminal, immutable).
- **Reconciliation Item**: one matched/unmatched leg pair per `(batchId, paymentRef, eventType)`.
- **Discrepancy Case**: external ticket opened via Case Tracker (`WireMock` in test stand). Unique while `OPEN` per `(itemId, reasonCode)`.

## Kafka Topics (KRaft)

- `settleflow.acquirer.clearing.v1` — `CAPTURE`, `REFUND`, `CHARGEBACK` events (deduplicated by `(batchKey, paymentRef, eventType)`).
- `settleflow.acquirer.batch-closed.v1` — `SEALED` or `ABORTED` gate signal with `expectedEventCount` (may arrive out of order).
- `settleflow.ledger.postings.v1` — internal ledger snapshots (`POSTED` / `REVERSED`), upserted only when `updatedAt >= existing.source_updated_at`.

## Gate & Matching Outcomes

Gate passes only when `status == "SEALED"` and `distinct acquirer events == expectedEventCount`.

1. `MATCHED` — both legs exist, types match, ledger is `POSTED`, and amounts match exactly.
2. `AMOUNT_MISMATCH` — both legs exist, types match, amounts differ (`delta = acquirer - ledger`).
3. `TYPE_MISMATCH` — event type differs or ledger posting is `REVERSED`.
4. `ACQUIRER_ONLY` — acquirer event has no matching ledger posting.
5. `LEDGER_ONLY` — ledger posting has no matching acquirer event.
6. `ADJUSTED` / `WRITTEN_OFF` — terminal manual resolutions applied via API.
