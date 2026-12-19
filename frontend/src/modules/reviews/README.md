# reviews module

The sample flow lists and archives reviews. The service also exposes the create and update operations for later UI work.

The module demonstrates the `ui → hooks → services` boundary:

- `pages/MyReviewsPage.tsx` owns route-level composition.
- `ui/MyReviewsList.tsx` renders the list, filters loaded reviews and asks for confirmation before archiving.
- `hooks/useMyReviews.ts` owns loading, pagination, errors and the one-at-a-time archive guard.
- `services/reviewService.ts` owns endpoint calls and uses `shared/http/httpClient` for every request.

For a partner stay, use the platform ID from the catalogue or booking with both
`reviewService.getForProvider(providerId, { platformId })` and
`reviewService.create(providerId, payload, { platformId })`. It belongs in the query.
Omitting it selects `platform-14`. List limits are 1–50, defaulting to 10.

UI and hooks must not call `fetch` or the HTTP helper directly (FE-L02). Headless controls provide behavior only; this module supplies their visible presentation.

Run `npm test -- MyReviewsList.test.tsx` from `frontend/` to exercise cancellation, repeated confirmation, overlapping archive attempts and filtering across pages. The tests also check that **Try again** reopens confirmation for a failed archive and reuses the cursor for a failed page request.

If DELETE returns `404 REVIEW_NOT_FOUND`, the hook removes that row without showing
a new archive confirmation. Other errors keep the row visible for retry.

For the mobile layout check, return a review with `comment` set to `'https://example.test/' + 'a'.repeat(84)` in the HTTP-26 fixture. Open `/reviews/me` at 390 CSS pixels. The entire URL should wrap inside the card, and `document.documentElement.scrollWidth` should equal `window.innerWidth`.
