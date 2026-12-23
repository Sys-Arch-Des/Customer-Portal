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

HTTP-20 defines the group rules but its response DTO is pending M2-30.
The isolated adapter in `modules/bookings/services/bookingService.ts` assumes
`data.items` and `data.nextCursor`. Each stay uses `bookingId`, `platformId`,
`providerId`, `providerName`, `checkIn`, `checkOut`, `group`, `reservationStatus`,
`reviewEligibilityStatus` and an offset-aware `reviewEligibleFrom`.
Confirm these fields with Booking before integrated acceptance. No client fixture
is used at runtime. Only NOT_REVIEWED stays with eligible evidence and an
APPROVED or COMPLETED reservation can open the form. Rating revalidates the
stay on write. A rejected stay can be refreshed from the picker.

HTTP-20 does not yet specify a group filter. Until Booking confirms support
in #54, the picker reads cursor pages and checks eligibility on each stay.
A page containing only active or past bookings can therefore require another
**Load more stays** action. If Booking supports `group=NOT_REVIEWED`, send it
on the first and all subsequent cursor requests, retain the eligibility checks,
and verify pagination with a customer who has a long booking history.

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
