# Escrow design (M2-27)

Status: **CP proposal for Team 13**, 16 Dec 2026, revised 17 Dec after review. The rules below become binding once Team 13
accepts them and both API contracts are updated (see [Contract changes](#contract-changes)).

Implementation: rules 1, 5 and 6 are implemented in Payment and Booking by M2-41
([#65](https://github.com/Sys-Arch-Des/Customer-Portal/issues/65)), behind `cp.payment.escrow.enabled` (off by
default); see the [payment README](README.md#escrow-capture-m2-41). M2-48 implements the release and refund guard below. The deadline is derived from captured_at.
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
| Gateway | PayPal, the only M2 gateway since VNPAY was dropped on 19 Dec (D4). |
| When escrow applies | A PayPal checkout for a provider that has a verified PayPal receiver in `provider_account_registry` (R4), with check-in at most 150 days after capture (rule 4). Other PayPal checkouts use pay-now. |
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

1. CP creates a PayPal order with `intent=AUTHORIZE` for the locked gateway amount (the full PP-08 price converted to USD for VND quotes under D28).
2. After buyer approval CP authorizes the order and records the authorization ID.
3. CP captures only if the quote is still `HELD` and `expiresAt` has not passed. The capture
   runs within the 10-minute hold (D5), well inside PayPal's 3-day
   [honor period](https://developer.paypal.com/payment-methods/auth-honor).
4. If the quote expired first, CP voids the authorization and closes the order. No PP-04 is sent
   and no refund is needed. This is the reason to authorize first instead of using
   `intent=CAPTURE`.
5. CP maps the [capture status](https://developer.paypal.com/api/payments/v2/definitions/capture_status_details)
   as follows. Only `COMPLETED` reaches PP-04 (CP-MONEY-U04).

   | Capture result | CP payment status | Next step |
   |---|---|---|
   | `COMPLETED` | `CAPTURED_HELD` | Send PP-04. |
   | `PENDING` | `PAYMENT_PENDING` | Store the capture ID. Settle by a verified `PAYMENT.CAPTURE.*` webhook or a capture query. |
   | `DECLINED` or `FAILED` | `FAILED` | Show the cause. The customer may retry while the hold is valid. |
   | No response or timeout | `UNKNOWN_REQUIRES_RECONCILIATION` | Query the authorization and its captures. |

   While a capture is `PAYMENT_PENDING` or unknown, CP blocks another attempt and a provider
   switch for the order, sends no PP-04 and never shows the order as paid. A pending capture that
   completes before `expiresAt` continues to PP-04. One that completes after `expiresAt` still goes
   to PP-04, which answers `QUOTE_EXPIRED` by PP's clock (D20), and CP refunds it once (CP §8.6).
   A pending capture that ends `DECLINED` becomes `FAILED`, and retry is allowed again while the
   hold is valid.
6. A captured payment is `CAPTURED_HELD` in the platform merchant account. PP keeps that status
   in its mirror after `RELEASE` succeeds (PP §4.11, R14). The CP-05 payout item reference
   becomes `releaseReference`. A later refund still updates the payment status. `VOID` never applies after capture.

If PP-04 rejects the order, CP compensates by refunding the capture once (CP §8.6), as on the
pay-now path.

### 2. Release on approval

- PP sends `RELEASE` after the approval commits, with the full captured `gatewayAmount`. At most one
  release per booking can succeed.
- CP matches the command to the accepted-booking binding (CP §8.8), resolves the `ACTIVE` receiver from rule 6 by
  `(platform_code, pp_provider_id, PAYPAL, RELEASE_PAYEE)`, never a `RETURN_SOURCE` row, and creates a single-item payout with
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
- **Idempotent submission.** Before the first call CP stores the operation with
  `sender_batch_id = rs-release-<operationId>` and the exact payout payload, then submits. Every
  retry, restart and PP-09 resend reuses both. PayPal
  [rejects a reused `sender_batch_id` for 30 days](https://developer.paypal.com/api/payments.payouts-batch/v1/payouts-post)
  and links the original batch in the error, so a lost create response cannot pay twice: CP
  follows the link and reconciles from the original batch. After 30 days CP never resubmits an
  unresolved release automatically. It stays `UNKNOWN_REQUIRES_RECONCILIATION` for the operator
  (Dinh), who settles it from the stored IDs.
- After a final `FAILED` the booking stays `APPROVED` and the payment stays `CAPTURED_HELD`.
  PP may send a new `RELEASE` with a new `operationId` once Team 13 has corrected the receiver,
  unless a refund guard exists (rule 4). A resend with the same key returns the stored result
  (PP §4.9).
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
  `originalCaptureReference` and the full captured `gatewayAmount`.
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
    The 150-day limit and the refund deadline below keep every allowed cancellation inside
    that window.
- **Refund guard.** PP-09 is keyed by `operationId`, so a `REFUND` can reach CP before an earlier
  `RELEASE`. When CP accepts a `REFUND`, it records a refund guard on the `cpPaymentId` under the
  payment's row lock before doing anything else. Every `RELEASE` checks the guard under the same
  lock before submission. A `RELEASE` that is unsubmitted or arrives after the guard ends with
  CP-05 `FAILED` and `failureCode=RELEASE_SUPERSEDED_BY_REFUND`. This also applies to its resends
  and to a new `operationId`, so CP submits no new payout. A release already submitted is settled
  as described above.
- **Refund deadline.** CP stores `refund_deadline = capture time + 180 days`. Escrow is offered
  only when check-in is at most 150 days after capture, which leaves at least 30 days for release
  reconciliation after the last allowed cancellation. If a refund is still unsubmitted 14 days before
  the deadline, Payment raises an operator alert (Dinh) to settle the release by hand.
  The deadline only limits **submission**. `REFUND_WINDOW_EXPIRED` applies in two cases: the
  refund was never submitted before the deadline, or PayPal conclusively rejected it as outside
  the refund window. Only then does CP-05 report `REFUND` `FAILED` with that code, and the
  customer sees the cause. A refund that was submitted, is `PENDING`, or has an unknown outcome is
  never failed by the clock. CP keeps reconciling the original operation (D19) until PayPal
  reports `COMPLETED` or a definitive failure. No replacement return may start while it is
  unresolved. Any return after a definitive expiry or failure is a manual platform payout agreed
  with Team 13, outside M2 automation, and it starts only after the operator has verified that the
  original refund did not pay.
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

Agreed with Team 13 on 17 Dec in CP contract §8.8 (API_CONTRACT_SQUAD7 #3, `68e0639`). The
registry key is `(platform_code, pp_provider_id, gateway, purpose)`. `RELEASE` uses
`purpose=RELEASE_PAYEE`, which holds the PayPal receiver and `receiverType`. Team 13 sends one
JSON file over the private channel by 26 Dec, and Team 14 loads and tests it by 30 Dec. A
provider without an `ACTIVE` `RELEASE_PAYEE` gets pay-now, and so does a stay whose check-in is
more than 150 days after capture. PP-09 still carries only `providerId` (R4).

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
6. Unclaimed payout: while the item is `UNCLAIMED`, `RELEASE` stays `PENDING` with no CP-05, and
   the payment stays `CAPTURED_HELD`. Then either the receiver claims it (`SUCCESS`, CP-05
   `SUCCEEDED`), or the item is returned or fails (CP-05 `FAILED`, booking still `APPROVED`).
7. Pending capture: `PENDING → COMPLETED` before and after `expiresAt`, and `PENDING → DECLINED`.
   Retry and PP-04 are blocked while pending. The late completion is refunded once.
8. Lost payout response: the create call succeeds at PayPal but CP loses the reply, then restarts
   and receives a PP-09 resend. Result: one payout and one CP-05.
9. Refund first: `REFUND` arrives before a delayed `RELEASE`, then the `RELEASE` is resent.
   Result: zero payouts and CP-05 `RELEASE_SUPERSEDED_BY_REFUND`.
10. Refund deadline: with an injected clock, a refund blocked near day 166 raises the alert, and
    one still unsubmitted past day 180 reports `REFUND_WINDOW_EXPIRED`. A refund submitted on day
    179, still `PENDING` on day 180 and `COMPLETED` on day 181 produces exactly one CP-05
    `SUCCEEDED`, with no failure before completion and no manual payout.

Cases 1–6 run against the PayPal sandbox. The terminal steps of case 6 and cases 7–10 run as
Payment Service integration tests with a stubbed PayPal client, because the sandbox cannot be
made to return them on demand.

## Contract changes

Already in CP contract v0.6 on API_CONTRACT_SQUAD7 #3: the pending-release rule during
cancellation and the D18 proposal in §8.13, CP-05 for every terminal outcome in §8.8 (`4dc97a0`),
and provider registration in §8.8 (`68e0639`). After Team 13 agrees, apply the rest:

- **CP §8.13:** replace the "Escrow already released" row with `REFUND` of the original capture
  from the platform merchant account, without reclaiming funds from the provider.
- **CP §8.15:** add the PayPal specifics from rules 1–4: capture status mapping, idempotent
  payout submission, the refund guard, the 150-day limit and the refund deadline.
- **CP §8.8:** add escrow after release to the `REFUND` row and the payout status mapping to
  `RELEASE`. State that `PAYOUT` is `UNSUPPORTED` for PayPal in M2.
- **CP D17:** resolved for PayPal by the #104 sandbox run.
- **CP D18:** mark as agreed with the cutoff and refund rules from rule 4.
- **PP §4.7, §4.11 and D18:** the matching rows. After release, `REFUND` is requested.
- **Provider-Portal `staging` copy** (`Documents/API Contract provider portal.md`): it is still
  PP v0.5. It lacks `CAPTURED_HELD`, calls escrow a bonus and allows `VOID` in §4.1, §4.7 and
  §4.11. Replace it with the merged PP v0.6.
