# Branch naming

- **Long-lived branch:** `main` only. It is protected: changes arrive through a PR with one approval and green CI (`backend`, `frontend`).
- Delete the branch after merge.

## Template

```text
<type>/m2-<NN>-<short-slug>
<type>/<short-slug>              # work without a task, e.g. a hotfix or docs
```

## Types and rules

- **Types:** `feat`, `fix`, `hotfix`, `refactor`, `test`, `docs`, `chore`, `ci`
- **Rules:** lowercase kebab-case (`[a-z0-9-]`), two-digit task number `m2-NN`, at most 60 characters, no personal names or underscores.

## Examples

```text
feat/m2-13-register-activate
feat/m2-14-login-jwe-lockout
feat/m2-20-booking-quote-idempotency
ci/m2-04-ci-required-checks
chore/m2-08-machine4-start-oidc
docs/m2-26-erd-as-built
```
