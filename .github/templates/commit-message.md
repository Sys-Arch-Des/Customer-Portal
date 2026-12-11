# Commit message

## Template

```text
<type>(<scope>): <imperative lowercase summary>

[optional body: why, wrapped at 72 chars]

Refs: #<issue>
Closes: #<issue>
```

- **Types:** `feat`, `fix`, `refactor`, `test`, `docs`, `chore`, `ci`, `perf`, `style`, `build`, `revert`
- **Scopes:** `identity`, `search`, `rating`, `membership`, `event`, `booking`, `payment`, `notification`, `gateway`, `discovery`, `messaging`, `frontend`, `headless`, `db`, `infra`, `machine4`, `contract`, `ci`, `security`, `docs`
- **Rules:** imperative mood, lowercase start, no trailing `.`, at most 72 characters (ideally 50). For a breaking change add `!` after the scope and a `BREAKING CHANGE:` footer, for example a changed Kafka payload.

## Examples

```text
feat(identity): route email login through routing redis and directory
```

```text
fix(booking): return 409 when an idempotency key is reused with another body

Refs: #44
```

```text
feat(messaging)!: add attempt to the kafka envelope

BREAKING CHANGE: consumers must echo attempt in replies (contract §1.3)
```

## Setup

```bash
git config commit.template .github/templates/.gitmessage
```
