# Financial Formulas, Rounding, and Dual Control

## Currencies & Precision

- `USD`: scale `2`
- `EUR`: scale `2`
- `JPY`: scale `0`
- `fixedFee = fixedFeeMinor * 10^(-scale)` (for example, `USD`/`EUR` `fixedFeeMinor = 30` → `0.30`; `JPY` `fixedFeeMinor = 50` → `50`).
- Intermediate arithmetic uses `scale = 6` (`RoundingMode.HALF_EVEN` when dividing by `10000` for percentage fee and rolling reserve).
- Final rounding uses **Banker's Rounding (`RoundingMode.HALF_EVEN`)** once at the final output stage.

## Formulas (Eligible Items Only)

Only items with `includedInTotals == true` (`MATCHED` or `ADJUSTED`, and no `OPEN` discrepancy case) enter totals:

- `grossCaptured` = sum of `CAPTURE` effective amounts
- `totalRefunds` = sum of `REFUND` effective amounts
- `totalChargebacks` = sum of `CHARGEBACK` effective amounts
- `processingFees` = for each `CAPTURE`: `amount * interchangeBps / 10000 + fixedFee` (accumulated at `scale = 6`)
- `rollingReserve` = `max(0, grossCaptured - totalRefunds) * rollingReserveBps / 10000` (chargebacks excluded from reserve base; computed at `scale = 6`)
- `netPayout` = `roundHalfEven(gross - refunds - chargebacks - fees - reserve, scale)` computed from the **unrounded `scale = 6` intermediates**, not from the already-rounded output totals.

## Payout Decision, Dual Control, and Roles

Payout routing and high-value dual control evaluate the **rounded `netPayout`**:

- `netPayout >= payoutThreshold` → `PAYOUT_SCHEDULED`
- `0 <= netPayout < payoutThreshold` → `CARRIED_FORWARD`
- `netPayout < 0` → `DEBIT_REQUIRED`
- `requiresDualControl = abs(netPayout) > highValueThreshold` (strict `>`; exact equality does **not** trigger dual control).
- `canSelfApprove = !requiresDualControl` (whether the adjuster may approve their own high-value threshold tier).
- `approvalAllowed = roleAllowed && !(requiresDualControl && sameActor)`:
  - `roleAllowed` requires `requestedApproverRole == null || requestedApproverRole == FINANCE_APPROVER`.
  - `sameActor` is true when both `lastAdjustedBy` and `requestedApprover` are non-null and equal.
  - On the live API, missing/wrong role returns `403 FORBIDDEN`; high-value self-approval returns `403 DUAL_CONTROL_VIOLATION`.
