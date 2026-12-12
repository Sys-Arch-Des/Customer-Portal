# reviews module

The sample flow lists and archives reviews. The service also exposes the create and update operations for later UI work.

The module demonstrates the `ui → hooks → services` boundary:

- `pages/MyReviewsPage.tsx` owns route-level composition.
- `ui/MyReviewsList.tsx` owns feature markup and styling.
- `hooks/useMyReviews.ts` owns loading, errors, filtering state, and archive orchestration.
- `services/reviewService.ts` owns endpoint calls and uses `shared/http/httpClient` for every request.

UI and hooks must not call `fetch` or the HTTP helper directly (FE-L02). Headless controls provide behavior only; this module supplies their visible presentation.
