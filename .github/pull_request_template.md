<!-- Base branch: main (protected: 1 approval + CI backend & frontend). Title: <type>(<scope>): <summary> (M2-NN) -->

## Issue

- **Task:** `M2-NN`
- **Link:** Closes #<!-- issue --> <!-- use "Refs #" for a partial PR -->

## Summary

- <!-- What changed -->
- <!-- Why, and any API contract, ERD (migration), C4 or UI impact -->

## Verification

- **Backend:** <!-- `cd backend && mvn -B verify` -> Pass / N/A -->
- **Frontend:** <!-- `cd frontend && npm run build && npm test` -> Pass / N/A -->
- **Evidence (acceptance criteria):** <!-- test names, request/response, logs or screenshots -->

## Definition of done

- [ ] Acceptance criteria demonstrated; evidence (screenshot, log or test name) linked in the issue
- [ ] Unit and integration tests added and passing in CI
- [ ] Reviewed by the named reviewer; each comment and how it was addressed recorded in the issue (TW-M02)
- [ ] Integration: merged to main and verified in the integrated environment with the services and partner topics it uses; smoke suite has no regression (tick in the issue after merge)
- [ ] Deployment: container image builds and runs on the machine named in the issue (CI runner, Machines 1–2, 3 or 4); smoke test passes (TW-U01)
- [ ] API contract, ERD or C4 updated if an interface, table or component changed
- [ ] No secrets, `.env`, keys or connection strings with passwords committed
- [ ] Board card moved through Sprint Backlog → In progress → In review → Integration → Deploy → Done with no stage skipped

<!-- Reviewers: label findings P0–P3, see .github/templates/pr-code-review.md and pr-review-actions.md -->
