# Code review guide and template

How Team 14 reviews pull requests. Goal: find real defects and real risks with evidence. Do not pad a review with style nitpicks or guesses.

## 1. Principles

1. **Review only.** Do not push, rebase or resolve threads on someone else's PR unless asked.
2. **Use the real scope.** Check the PR's base, head and the diff against the merge base (`gh pr diff <PR>`), not your local branch.
3. **Trace behaviour, not only changed lines.** Follow callers, Kafka producers and consumers, state transitions, database constraints and error responses beyond the hunk.
4. **Six-question test before a formal finding (P0–P3).** Answer yes to all six:
   - Is the behaviour actually wrong or materially risky?
   - Is there a realistic path that triggers it?
   - Can you name the impact or the broken rule (acceptance criterion, SRS ID, contract section, decision Dn)?
   - Did this PR introduce, change or expose it?
   - Is it not already guarded by another layer?
   - Would you confidently ask the author to change code for it?
5. **One root cause, one finding.** Anchor it where the fix belongs; mention other places in the text.
6. **A re-review is a full review.** Check each earlier finding, then review the whole updated diff.
7. **Report honestly.** State only commands you ran. Separate failures caused by the PR from local problems (for example Docker not running).

## 2. Severity (P0–P3)

Severity = impact × likelihood × scope, not the size of the fix. A one-line bug in a JWE check can be P0.

| Level | Meaning and merge impact | RoomScanner examples |
|---|---|---|
| **P0 · Critical** | Stop: money moved wrongly, data loss, exploitable security flaw, unrecoverable state | A second PP-04 for one order, so two reservations and two captures; a PSP callback trusted without signature or amount check; a JWE key, PSP secret or `.env` committed; Gateway accepts a client-sent `X-User-Id` |
| **P1 · High** | Block merge (`REQUEST_CHANGES`): major correctness or authorization bug, data corruption, crash | A timeout treated as REJECTED and refunded; `customerId` taken from the request body; revoked JWE still accepted; login queries every shard; a stack trace in the error body; a Kafka payload not matching the contract |
| **P2 · Medium** | Normally fix before merge: realistic edge case, missing validation, race | Email uniqueness case-sensitive; same `Idempotency-Key` with another body not returning 409; rating cache not evicted on archive; reply matched without `correlationId`; validation error without `fieldErrors` |
| **P3 · Low** | Usually non-blocking: small robustness or concrete maintainability risk | Missing STOMP unsubscribe on unmount; a repeated directory lookup that a cache already covers. Never use P3 for style |

Use **[Question]** or **[Nit]** for clarifications and optional suggestions instead of P0–P3.

## 3. Review process

### Phase 1 · Context
- `gh pr view <PR> --json number,title,baseRefName,headRefName,headRefOid,body`
- Read the linked issue (acceptance criteria and DoD), the relevant contract section, ERD page and C4 diagram.

### Phase 2 · Intended change
- What problem is solved, which behaviour changes, which rules must stay the same, which service or module boundaries are touched.

### Phase 3 · Deep review (use the sections that apply)

- **Booking and payment correctness**
  - Order states (`PAYMENT_PENDING` → `PAYMENT_VERIFIED` → `BOOKING_SUBMISSION_PENDING` → `BOOKING_ACCEPTED` / `BOOKING_REJECTED` / `RECONCILIATION_REQUIRED` → `COMPENSATION_*`) and payment states stay separate from the PP reservation state.
  - One winning payment attempt per order; PP-04 only after a verified capture; refund once only after a definitive rejection; UNKNOWN goes to reconciliation.
  - Idempotency: `(customer_id, operation, idempotency_key)` with a request hash; Kafka inbox dedup by `messageId`; newer `reservationVersion` only.
- **Security and trust boundaries**
  - Gateway returns 401 for missing, invalid, expired or revoked JWE; ownership and role checks return 403.
  - Identity comes from the Gateway headers set after JWE validation, never from the body.
  - PSP callbacks verified on the server; the return URL is display only.
  - No passwords, tokens, passport numbers or payment secrets in logs, Kafka payloads or error bodies.
  - No `.env`, keys or real personal data committed.
- **Microservice and frontend architecture**
  - A service reads and writes only its own databases; other services are reached through Kafka (BE-U02, BE-U03). Controllers do not call repositories directly.
  - Frontend: UI → hook → service; only `shared/http` calls `fetch`; headless modules import no business module (FE-L01–L04, FE-U01–U02).
- **Data and migrations**
  - Schema changes are Flyway migrations (`ddl-auto: validate`); FKs only inside one database; cross-service IDs are logical references.
  - Shard routing goes through the directory; no scans of unrelated shards (CP-LOGIN-U03, CP-RATING-U02).
  - Constraints and CHECKs match the ERD; migrations are safe for existing rows.
- **Kafka and integration**
  - Envelope from `cp-messaging`; send and reply topics as in the contract; resend keeps `correlationId` and business IDs (D1); topic names and payload fields match the contract exactly.
- **Errors, concurrency and resilience**
  - Error body `{ error: { code, message, retryable, fieldErrors? } }`; 503 with `Retry-After` when unavailable.
  - Race conditions (last room, two attempts succeeding), timeouts on external calls (PP, PSP, SES, Cloudinary).
- **Tests and traceability**
  - Positive, negative and boundary cases (400 / 401 / 403 / 409 / 503). Tests do not mock away the rule under test.
  - README, contract, ERD or C4 updated when behaviour or an interface changes.

### Phase 4 · Re-review
For each earlier finding pick one: **Resolved**, **Partially resolved**, **Still present**, **Regressed**, **Superseded** or **No longer applicable**. Then review the full updated diff again.

### Phase 5 · Validate without changing anything
- Backend module: `cd backend && mvn -pl <module> -am test`
- Backend all: `cd backend && mvn -B verify`
- Frontend: `cd frontend && npm run build && npm test`
- Local stack when needed: `docker compose -f infra/docker-compose.yml --env-file .env up -d`
- Do not run formatters that rewrite files, reset databases or push during a review.

### Phase 6 · Publish
- Anchor each finding to the smallest changed line range. Inline comments must fall inside the diff.
- Publish P0–P2 inline; keep P3 as non-blocking.
- Choose the review action per [`pr-review-actions.md`](./pr-review-actions.md).
- Copy each P0–P2 finding and its resolution into the task issue (TW-M02).

## 4. Output templates

### A · Review with findings

```markdown
### Review comments

#### `<path>:<line or start-end>`

**[P1] <short actionable title>**

<What is wrong and the realistic trigger, for example the request, role or race.>

<The impact or the broken rule (acceptance criterion, SRS ID, contract section) and the direction of the fix.>

#### `<path>:<line>`

**[P2] <short actionable title>**

<One or two paragraphs: defect, trigger, impact, fix direction.>

### Review summary

Found <N> actionable issues (highest: P1). <One sentence on whether the approach is sound.>
<Whether this blocks merge (REQUEST_CHANGES or COMMENT / APPROVE) and any validation gap, for example "Kafka not running locally, relied on CI".>
```

### B · Clean review

```markdown
### Review summary

No actionable issues found in `<files or scope reviewed>`. Verified `<checks actually run>`.
```
