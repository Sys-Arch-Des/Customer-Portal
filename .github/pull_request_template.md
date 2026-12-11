## What this PR does

Closes #<issue>

<!-- One or two sentences: what changed and why. Link the contract section, ERD page or C4 diagram if relevant. -->

## How to test

<!-- Commands, requests or screens a reviewer can use to check the change. -->

## Definition of done
- [ ] Acceptance criteria demonstrated; evidence (screenshot, log or test name) linked in the issue
- [ ] Unit and integration tests added and passing in CI
- [ ] Reviewed by the named reviewer; each comment and how it was addressed recorded in the issue (TW-M02)
- [ ] Integration: verified in the integrated environment with the services and partner topics it uses; smoke suite has no regression
- [ ] Deployment: container image builds and runs on its target machine; smoke test passes (TW-U01)
- [ ] API contract, ERD or C4 updated if an interface, table or component changed
- [ ] Board moved through Sprint Backlog → In progress → In review → Integration → Deploy → Done with no stage skipped

## Review severity

Reviewers start each comment with a level. The author fixes or answers every P0–P2 comment before merge and records how in the issue (TW-M02).

| Level | Meaning | Merge |
|---|---|---|
| **P0** | Blocker: wrong money or booking outcome, data loss, security hole, broken build or contract | Must fix before merge |
| **P1** | Major: requirement or acceptance criterion not met, missing test for a key path, wrong error handling | Must fix before merge |
| **P2** | Minor: unclear code, small edge case, naming, missing doc | Fix now or open a follow-up issue and link it |
| **P3** | Nit or suggestion: style, optional improvement | Author decides |

Example: `P1: HTTP-19 accepts a repeated Idempotency-Key with a different body; it should return 409.`

## Review record
<!-- Filled by the author after review: list each P0–P2 comment and how it was addressed. -->
| Comment | Level | How it was addressed |
|---|---|---|
| | | |
