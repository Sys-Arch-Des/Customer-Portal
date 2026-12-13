# reviews module

The sample flow lists and archives reviews. The service also exposes the create and update operations for later UI work.

The module demonstrates the `ui → hooks → services` boundary:

- `pages/MyReviewsPage.tsx` owns route-level composition.
- `ui/MyReviewsList.tsx` renders the list, filters loaded reviews and asks for confirmation before archiving.
- `hooks/useMyReviews.ts` owns loading, pagination, errors and the one-at-a-time archive guard.
- `services/reviewService.ts` owns endpoint calls and uses `shared/http/httpClient` for every request.

UI and hooks must not call `fetch` or the HTTP helper directly (FE-L02). Headless controls provide behavior only; this module supplies their visible presentation.

Run `npm test -- MyReviewsList.test.tsx` from `frontend/` to exercise cancellation, repeated confirmation, overlapping archive attempts, retry after failure and filtering across pages. The tests render the list and mock only the HTTP responses.
