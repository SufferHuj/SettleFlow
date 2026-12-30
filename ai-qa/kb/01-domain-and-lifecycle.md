# SettleFlow Domain & Lifecycle

SettleFlow is a clean-room merchant acquiring clearing, reconciliation, and settlement service.

## Core Entities

- **Merchant**: currency (`USD`, `EUR`, `JPY`), `interchangeBps`, `fixedFeeMinor`, `rollingReserveBps`, `payoutThreshold`, `highValueThreshold`.
- **Settlement Batch**: daily clearing window keyed by `batchKey` with states:
  `INGESTING` → `GATE_FAILED` (recoverable) | `NEEDS_REVIEW` | `READY_FOR_APPROVAL` → `APPROVED` → `SETTLED` (terminal, immutable).
  If recalculation runs on an `APPROVED` batch: approval is retained only when `hasUnresolved == false` and `netPayout` is unchanged (`compareTo == 0`); otherwise approval is cleared and the batch rolls back to `READY_FOR_APPROVAL` (or `NEEDS_REVIEW` when unresolved items or open cases exist).
- **Reconciliation Item**: one matched/unmatched leg pair per `(batchId, paymentRef, eventType)`.
- **Discrepancy Case**: external ticket opened via Case Tracker (`WireMock` in test stand). Unique while `OPEN` per `(itemId, reasonCode)`. Opening a case is rejected on `MATCHED` items (`409 INVALID_ITEM_STATE`) and `SETTLED` batches (`409 INVALID_BATCH_STATE`).

## Kafka Topics (KRaft)

- `settleflow.acquirer.clearing.v1` — `CAPTURE`, `REFUND`, `CHARGEBACK` events (deduplicated by `(batchKey, paymentRef, eventType)`).
- `settleflow.acquirer.batch-closed.v1` — `SEALED` or `ABORTED` gate signal with `expectedEventCount` (may arrive out of order).
- `settleflow.ledger.postings.v1` — internal ledger snapshots (`POSTED` / `REVERSED`), unique per `paymentRef` and upserted only when `updatedAt >= existing.source_updated_at`.

## Gate & Matching Outcomes

Gate passes only when `status == "SEALED"` and `distinct acquirer events == expectedEventCount`.

1. `MATCHED` — both legs exist, types match, ledger is `POSTED`, and amounts match (`compareTo == 0`).
2. `TYPE_MISMATCH` — event type differs or ledger posting is `REVERSED` (takes precedence over `AMOUNT_MISMATCH`).
3. `AMOUNT_MISMATCH` — both legs exist, types match, ledger is `POSTED`, and amounts differ (`delta = acquirer - ledger`, formatted without trailing zeros in `mismatch_details.delta`).
4. `ACQUIRER_ONLY` — acquirer event has no matching ledger posting.
5. `LEDGER_ONLY` — ledger posting has no matching acquirer event.
6. `ADJUSTED` / `WRITTEN_OFF` — manual resolutions applied via API. They are protected from Kafka overwrite (`resolution_action IS NULL`), close open cases for the item, and update `lastAdjustedBy`. They are **not** terminal: until the batch is `SETTLED`, they can still be re-resolved via API (only `MATCHED` items are blocked with `409 INVALID_ITEM_STATE`).
