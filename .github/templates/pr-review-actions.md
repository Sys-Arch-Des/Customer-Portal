# Review actions: Comment / Approve / Request changes

| Action | When |
|---|---|
| `COMMENT` | Questions, non-blocking notes, or reviewing your own PR (authors cannot approve or request changes on their own PR) |
| `APPROVE` | No open P0–P2, acceptance criteria met, CI green |
| `REQUEST_CHANGES` | Any P0 or P1, an unaccepted P2, a security or money-safety flaw, or a failing check |

## Inline comment

```markdown
**[P0|P1|P2|P3] <short title>**

<What is wrong, how it is triggered, the impact, and the direction of the fix.>
```

Non-blocking:

```markdown
**[Question]** <clarification about behaviour, the contract or the SRS>
```

```markdown
**[Nit, non-blocking]** <optional small improvement>
```

## Review summary: `COMMENT`

```markdown
Reviewed `<M2-NN / scope>` (`<head-sha-short>`).
- **Findings:** <counts by severity, or "questions only">
- **Checks:** <commands run, or "static review only; CI pending">
- **Next:** <what needs clarification>
```

## Review summary: `APPROVE`

```markdown
Approved for `M2-NN` (`<head-sha-short>`).
- Verified <acceptance criteria / service boundaries / security checks> and <tests run or green CI>.
- <Optional: "Left N non-blocking notes inline.">
```

## Review summary: `REQUEST_CHANGES`

```markdown
Changes requested for `M2-NN` (`<head-sha-short>`).
- **Blocking:** `[P1]` <title> (`<path>:<line>`): <one-line fix needed>
- **Checks:** <command or CI result>
- **Before re-review:** fix the blocking threads, add or update tests, keep CI green.
```

## Author replies

```markdown
Fixed in `<commit-sha>`: <brief fix and check run>. Ready for re-check.
```

```markdown
Kept as is because <SRS / contract / decision Dn reason>.
```

```markdown
Tracked in #<issue> (agreed with the reviewer). Resolving.
```

After the review, copy each P0–P2 finding and how it was addressed into the task issue (TW-M02).

## GitHub CLI

```bash
gh pr review <PR> --comment --body "..."
gh pr review <PR> --approve --body "..."
gh pr review <PR> --request-changes --body "..."
```
