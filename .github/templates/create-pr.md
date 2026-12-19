# Opening a pull request

- **Base branch:** `main`.
- **Title:** `<type>(<scope>): <summary> (M2-NN)`
  - `feat(identity): register and activate local accounts (M2-13)`
  - `fix(payment): verify the PayPal capture amount before marking success (M2-19)`
- **Issue links:** `Closes #<issue>` when the PR finishes the task; `Refs #<issue>` for a partial PR so the issue stays open.
- **Reviewer:** request the person named as reviewer in the issue (field *Task Reviewer* on the board).
- **New secret or env variable:** add the key (empty) to `.env.example` **and** map it into the service's `environment:` block in `infra/docker-compose.yml`. Containers do not load `.env`, so an unmapped secret stays empty.
- **Before requesting review:** CI is green, the PR body is filled in, the board card is in *In review*.
- **Merge:** after one approval and green `backend` and `frontend` checks. Prefer *Squash and merge* so `main` keeps one commit per task.

The PR body is loaded automatically from [`../pull_request_template.md`](../pull_request_template.md).

## GitHub CLI

```bash
# Open the browser form with the template
gh pr create --base main --web

# Create from the CLI
gh pr create --base main --title "feat(booking): quote and hold (M2-20)" \
  --body-file .github/pull_request_template.md --reviewer <github-user>
```
