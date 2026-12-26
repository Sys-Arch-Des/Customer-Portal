# reviews module

## M2-32 customer flows

- From a provider's rooms, **Read guest reviews** opens the public
  `/providers/:providerId/reviews` route (HTTP-23). The fractional summary uses the
  catalogue aggregate. Individual cards show each guest's overall score.
- From **My reviews** at `/reviews/me` (HTTP-26), choose **Write a review** at
  `/reviews/new`. Choose an eligible stay, rate it and optionally add category
  scores, up to two presets per category (HTTP-24) and a comment of up to
  1,000 words and 20,000 Unicode code points. Both limits apply to new and
  edited comments. Publishing (HTTP-25) returns to the active list.
- **Edit review** preloads the saved scores and selections. Clearing a comment
  sends null. Clearing a category removes it from the replacement array.
  **Archive review** asks for confirmation before DELETE (HTTP-27).
  Drafts and archived history have no read API in M2-24.

## Booking integration boundary

The picker reads [HTTP-20](../../../../backend/booking-service/README.md#http-20-list-own-bookings)
through `modules/bookings/services/bookingService.ts`. It follows `data.nextCursor`
across mixed groups. **Load more stays** remains available even if a page contains
no eligible stays. A rejected order has a null booking ID and cannot open the form.

The form requires a `NOT_REVIEWED` stay, an approved or completed reservation,
current eligible evidence and a reached eligibility instant. HTTP-25 receives
the PP booking ID as `sourceBookingId` and the platform in the query. Rating
rechecks the stay and enforces one active review.

For an integrated check, use an eligible completed stay. Publish a review with
two presets and check it in My Reviews and on the provider page. The stay should
move to Past. Edit the text, reload both lists and check the change. Archive
with confirmation. Both lists should lose the review and the stay should
reappear under **Write a review** if it remains eligible.

Run `npm test -- src/modules/reviews src/modules/search/SearchFlow.test.tsx`
from `frontend` for the HTTP boundary tests using synthetic responses.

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
