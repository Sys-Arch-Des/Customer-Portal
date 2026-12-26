# #75 · Joint escrow walkthrough · target 7 January 2027

**Pending Team 13 and #72.** Dinh operates CP and records sandbox references, Team 13 controls PP decisions and confirms receipt, Tri checks the evidence. Agree on contract versions, the D18 refund cutoff and responsibility after release before moving sandbox funds. Record unresolved decisions as blockers.

Use distinct synthetic bookings and sandbox accounts. Confirm the provider binding, active RELEASE_PAYEE, escrow switches, sandbox endpoint, supported currency and sufficient test balance. Compare both clocks and the quote expiry. Keep credentials, email, access tokens and raw callbacks out of issues. Store complete PSP references in restricted evidence and link a redacted copy.

| Case | Action | Evidence required |
| --- | --- | --- |
| A | Approve a sandbox authorization, capture and delay PP approval | Authorization and capture IDs, one PP-04 after capture, PENDING reservation, CAPTURED_HELD and platform receipt |
| B | Approve A and request RELEASE twice with the same operation ID | One transfer to the registered receiver, payout batch and item IDs, terminal CP-05 and matching PP state. Verify no second capture. |
| C | Cancel another held booking before release | Full refund against the original capture, refund ID, CP-05 and no later transfer even if RELEASE arrives late |
| D | Cancel an eligible released booking under the agreed D18 rule | Platform-funded refund, customer status and PP acknowledgement. Stop if the rule is unsigned. |
| E | Decline capture using an isolated sandbox fixture | No paid state and no PP-04. Preserve failure code. |
| F | Use an unclaimed test receiver | Pending release, no premature terminal CP-05. Check cancellation before refund. Record the final outcome separately. |
| G | Ask for standalone bank PAYOUT | Expect UNSUPPORTED for PayPal M2 under D17. Show the provider transfer in B separately. Log any requirement gap with the reviewer. |

Use isolated tests for lost payout replies, pending capture across expiry, reordering and deadline injection. Never disturb shared broker delivery. Preserve operation and payout keys across retries. If a provider result is unknown, stop new attempts and reconcile by the original reference. Do not count a stub as joint sandbox evidence.

Copy one row per observation to #75. Record pending transitions separately from terminal results.

| Case / time / builds | Order / booking / payment | Correlation / operation | PSP references / amount / currency | CP-05 / PP receipt | Verdict / evidence / defect owner / retest |
| --- | --- | --- | --- | --- | --- |
| Awaiting joint session | — | — | — | — | Not run |

Close only after reviewing both ledgers, resolving or assigning discrepancies and recording Tri's assessment.
