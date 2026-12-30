# Financial Formulas, Rounding, and Dual Control

## Currencies & Precision

- `USD`: scale `2`
- `EUR`: scale `2`
- `JPY`: scale `0`
- Intermediate arithmetic uses `scale = 6`.
- Final rounding uses **Banker's Rounding (`RoundingMode.HALF_EVEN`)** once at the final output stage.

## Formulas (Eligible Items Only)

Only items with `includedInTotals == true` (`MATCHED` or `ADJUSTED`, and no `OPEN` discrepancy case) enter totals:

- `grossCaptured` = sum of `CAPTURE` effective amounts
- `totalRefunds` = sum of `REFUND` effective amounts
- `totalChargebacks` = sum of `CHARGEBACK` effective amounts
- `processingFees` = for each `CAPTURE`: `amount * interchangeBps / 10000 + fixedFee`
- `rollingReserve` = `max(0, grossCaptured - totalRefunds) * rollingReserveBps / 10000`
- `netPayout` = `grossCaptured - totalRefunds - totalChargebacks - processingFees - rollingReserve`

## Payout Decision & 4-Eyes Control

- `netPayout >= payoutThreshold` → `PAYOUT_SCHEDULED`
- `0 <= netPayout < payoutThreshold` → `CARRIED_FORWARD`
- `netPayout < 0` → `DEBIT_REQUIRED`
- If `abs(netPayout) > highValueThreshold` and `lastAdjustedBy == approver`, approval is blocked with `403 DUAL_CONTROL_VIOLATION`.
