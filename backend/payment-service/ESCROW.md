# Escrow design (M2-27)

Status: **CP proposal for Team 13**, 16 Dec 2026. The rules below become binding once Team 13
accepts them and both API contracts are updated (see [Contract changes](#contract-changes)).
Refs [#51](https://github.com/Sys-Arch-Des/Customer-Portal/issues/51).

Sources: CP SRS v1.2 CP-MONEY-U04, PP SRS v1.2 PP-MONEY-U01 and PP-MONEY-M02, CP contract v0.6
§1.4, §8.5, §8.8, §8.13, §8.15, D6, D17, D18, R4 and R7, PP contract v0.6 §4.7, §4.9 and §4.11.
Sandbox evidence: the PayPal smoke run in
[#104](https://github.com/Sys-Arch-Des/Customer-Portal/pull/104) ([M2-07 #31](https://github.com/Sys-Arch-Des/Customer-Portal/issues/31))
completed `AUTHORIZE`, authorization, capture, a full refund and a payout to a sandbox
account (batch and item `SUCCESS`).

## Summary

| Topic | Decision |
|---|---|
| Gateway | PayPal only. VNPAY stays pay-now (D17): standard VNPAY PAY has no pre-authorization. |
| When escrow applies | A PayPal checkout for a provider that has a verified PayPal receiver in `provider_account_registry` (R4), with check-in at most 170 days after checkout. Other PayPal checkouts and all VNPAY checkouts use pay-now. |
| Before PP review | CP authorizes, confirms the quote is still held, and captures before PP-04. PP-04 carries `paymentStatus=CAPTURED_HELD` (R7). |
| Release trigger | Receptionist approval. PP sends one PP-09 `RELEASE` with `reasonCode=PROVIDER_APPROVED`. |
| Release mechanism | PayPal Payouts from the platform merchant account to the provider's registered PayPal receiver. |
| `PAYOUT` (to a bank) | `UNSUPPORTED` for PayPal in M2. The provider withdraws from its own PayPal account. |
| Cancellation cutoff (D18) | Accept PP's proposal: cancellable while `PENDING` or `APPROVED` and before the start of the check-in day in the property timezone. Full amount, no partial refunds or fees. |
| Return on cancellation | Always PP-09 `REFUND` of the original capture, whether or not the funds were released. No `RETURN_PAYOUT` and no `VOID` on the escrow path. |

## Flow

```mermaid
sequenceDiagram
    participant C as Customer
    participant CP as CP Booking + Payment
    participant PSP as PayPal Sandbox
    participant PP as PP Booking
    participant R as Receptionist
    CP->>PP: PP-08 quote and hold (expiresAt)
    C->>CP: HTTP-29 pay with PayPal
    CP->>PSP: Create order, intent AUTHORIZE
    C->>PSP: Approve
    CP->>PSP: Authorize
    alt Quote still held
        CP->>PSP: Capture authorization
        CP->>PP: PP-04 paymentStatus=CAPTURED_HELD
        PP-->>CP: ACCEPTED, booking PENDING
    else Quote expired before capture
        CP->>PSP: Void authorization (no money moved)
    end
    R->>PP: Approve booking
    PP->>CP: PP-09 RELEASE (PROVIDER_APPROVED)
    CP->>PSP: Payout to provider receiver
    CP->>PP: CP-05 RELEASE result
    Note over C,PP: Cancellation before check-in day
    PP->>CP: PP-09 REFUND (CUSTOMER_CANCELLED or PROVIDER_CANCELLED)
    CP->>PSP: Refund original capture
    CP->>PP: CP-05 REFUND result
```

## Rules

### 1. Authorize and capture before PP review

1. CP creates a PayPal order with `intent=AUTHORIZE` for the PP-08 `totalAmount`.
2. After buyer approval CP authorizes the order and records the authorization ID.
3. CP captures only if the quote is still `HELD` and `expiresAt` has not passed. The capture
   runs within the 10-minute hold (D5), well inside PayPal's 3-day
   [honor period](https://developer.paypal.com/payment-methods/auth-honor).
4. If the quote expired first, CP voids the authorization and closes the order. No PP-04 is sent
   and no refund is needed. This is the reason to authorize first instead of using
   `intent=CAPTURE`.
5. A failed or incomplete capture is `FAILED`. It is never shown as paid and never reaches PP-04
   (CP-MONEY-U04). A capture timeout is `UNKNOWN_REQUIRES_RECONCILIATION` until a PayPal query
   settles it.
6. A captured payment is `CAPTURED_HELD` in the platform merchant account. PP keeps that status
   in its mirror until `RELEASE` succeeds (PP §4.11). `VOID` never applies after capture.

If PP-04 rejects the order, CP compensates by refunding the capture once (CP §8.6), as on the
pay-now path.

### 2. Release on approval

- PP sends `RELEASE` after the approval commits, with the full `totalAmount`. At most one
  release per booking can succeed.
- CP matches the command to the accepted-booking binding (CP §8.8), resolves the receiver by
  `(platform_code, pp_provider_id, PAYPAL)` and creates a single-item payout with
  `sender_item_id = operationId`.
- Payout item status mapping:

| PayPal item status | CP acknowledgement or CP-05 |
|---|---|
| `SUCCESS` | CP-05 `SUCCEEDED` with the payout item ID as `providerOperationReference` |
| `PENDING`, `UNCLAIMED`, `ONHOLD` | `PENDING`. No CP-05 yet. CP keeps polling. |
| `FAILED`, `RETURNED`, `BLOCKED`, `REFUNDED`, `REVERSED` | CP-05 `FAILED` with PayPal's error name as `failureCode` |
| No result or timeout | `UNKNOWN_REQUIRES_RECONCILIATION` until a payout query settles it |

- An unclaimed payout is returned to the sender after
  [30 days](https://developer.paypal.com/api/payments.payouts-batch/v1/payouts-item-cancel).
  CP reports that as `FAILED`.
- After a final `FAILED` the booking stays `APPROVED` and the payment stays `CAPTURED_HELD`.
  PP may send a new `RELEASE` with a new `operationId` once Team 13 has corrected the receiver.
  A resend with the same key returns the stored result (PP §4.9).
- No platform fee is deducted in M2. The provider receives the full amount.

### 3. Payout to a bank

The contract keeps `PAYOUT` as a separate operation. SRS operation 4 moves funds from a
payment-provider account to a bank account. Without PayPal marketplace onboarding, CP has no API
to withdraw from a provider's PayPal account to that provider's bank. CP therefore answers
`PAYOUT` with `UNSUPPORTED` for PayPal in M2, and the provider withdraws in its own PayPal
account. The M2 report should state this limitation.

### 4. Cancellation and refund (D18)

- PP decides cancellability (PP §4.7). CP proposes to accept PP's D18 rule: `PENDING` or
  `APPROVED`, before the start of the check-in day in the property timezone, full amount.
- On the escrow path PP always requests `REFUND` of the original capture, with
  `originalCaptureReference` and the full `totalAmount`.
  - **Funds still held:** CP refunds the capture.
  - **Release not yet submitted to PayPal:** CP cancels the release first and reports CP-05
    `RELEASE` as `FAILED` with `failureCode=RELEASE_SUPERSEDED_BY_REFUND`, then refunds.
  - **Release submitted and `UNCLAIMED`:** CP cancels the payout item, then refunds.
  - **Release in flight or unknown:** CP queries PayPal until the release outcome is known, then
    refunds (CP §8.13).
  - **Funds already released:** CP refunds the capture from the platform merchant account. CP does
    not reclaim the released funds from the provider. CP-MONEY-M03 and U03 state that internal
    customer or provider balance tracking is not required.
- Reasons for `REFUND` instead of `RETURN_PAYOUT` after release:
  - PP-MONEY-U01 says escrow replaces the separate return payout for escrow bookings.
  - SRS operation 5 defines refund as returning a previously captured payment to the customer.
  - CP holds no credentials to send money from a provider's PayPal account.
  - PayPal accepts a refund for
    [180 days after payment](https://www.paypal.com/sg/cshelp/article/how-do-i-issue-a-refund-help101).
    Escrow is offered only when check-in is at most 170 days after checkout, so every
    cancellation allowed by the cutoff falls inside that window.
- CP processes operations for one `cpPaymentId` one at a time, so a refund and a release never
  run concurrently.
- Refund status follows CP §8.10: `REFUND_PENDING` until PayPal reports `COMPLETED`, then
  `REFUNDED`, or `REFUND_FAILED` with the cause. The booking stays cancelled in every case.

### 5. What the customer sees

| State | CP display |
|---|---|
| `CAPTURED_HELD`, booking `PENDING` | Paid, held until the provider confirms |
| Booking `APPROVED` | Confirmed (CP §8.10). Release results are not shown to the customer. |
| Cancelled, `REFUND_PENDING` | Cancelled, refund in progress |
| Cancelled, `REFUNDED` | Cancelled, refunded, with the refund reference |
| Cancelled, `REFUND_FAILED` | Cancelled, refund failed, with PayPal's cause |

### 6. Provider registration

Team 13 sends Team 14 the PayPal sandbox receiver for each escrow provider through a private
channel. Team 14 stores it in `provider_account_registry` with `gateway=PAYPAL` and marks it
verified after a test payout to that receiver reaches `SUCCESS`. A provider without a verified
receiver gets pay-now, and so does a stay whose check-in is more than 170 days away. PP-09
still carries only `providerId` (R4).

## Demonstration (SRS evidence)

PP-MONEY-U01 asks for held funds, approval and release, and cancellation and return outcomes.
CP-MONEY-U04 asks for capture before review and failed capture never shown as paid. The M2
demo runs these cases against the PayPal sandbox:

1. Capture before PP-04, booking `PENDING`, payment `CAPTURED_HELD`, funds visible in the
   platform sandbox account.
2. Approval, one payout `SUCCESS` to the provider sandbox account, no second capture.
3. Cancellation while held, refund `COMPLETED`.
4. Cancellation after release, refund `COMPLETED`.
5. Failed capture: no PP-04 and not shown as paid.
6. Unclaimed or failed payout: booking `APPROVED`, payment still `CAPTURED_HELD`, CP-05 `FAILED`.

## Contract changes

After Team 13 agrees, apply these changes in API_CONTRACT_SQUAD7:

- **CP §8.13:** replace the "Escrow already released" row with `REFUND` of the original capture
  from the platform merchant account, without reclaiming funds from the provider.
- **CP §8.15:** add the PayPal specifics from rules 1–3 and the provider registration rule.
- **CP §8.8:** add escrow after release to the `REFUND` row and the payout status mapping to
  `RELEASE`. State that `PAYOUT` is `UNSUPPORTED` for PayPal in M2.
- **CP D17:** resolved for PayPal by the #104 sandbox run. VNPAY escrow stays disabled.
- **CP D18:** mark as agreed with the cutoff and refund rules from rule 4.
- **PP §4.7, §4.11 and D18:** the matching rows. After release, `REFUND` is requested.
- **Provider-Portal `staging` copy** (`Documents/API Contract provider portal.md`): it is still
  PP v0.5. It lacks `CAPTURED_HELD`, calls escrow a bonus and allows `VOID` in §4.1, §4.7 and
  §4.11. Replace it with the merged PP v0.6.
