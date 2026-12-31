# Customer Portal frontend · M2-58

These three views replace the Milestone 1 frontend diagrams for [main at 7c7a3b1](https://github.com/Sys-Arch-Des/Customer-Portal/tree/7c7a3b1d8be6d0ed0cb9d2b7831a487ce8808b48). The views follow the Assignment 1 palette and use Helvetica with Arial as a fallback. Green arrows point from callers to dependencies or follow the labelled event. Double arrows indicate two-way traffic. Purple lines show live updates in FE-1 and the dotted callback in FE-3. Orange dashed lines distinguish the PayPal browser return from the server webhook. Dashed amber boxes mark planned integration work.

## Edit the diagrams

Download [RoomScanner-M2-58.drawio](RoomScanner-M2-58.drawio) and open it in draw.io with **File → Open from → Device**. Use the FE-1, FE-2 and FE-3 tabs to switch views. Double-click a shape or connector to change its text. Move a component to adjust its position while keeping its connections. The **Boundaries** layer holds the dashed frames separately from **Components and connectors**.

The draw.io file is an independent editable copy. The Python renderer only writes the SVG previews. When changing the architecture, update the draw.io file and the view definitions in `render.py` together, then regenerate the SVGs.

## FE-1 · Frontend container

![Customer browser, Nginx, gateway, backend services and partner boundaries](containers.svg)

The [SPA](../../../frontend/src/App.tsx) runs in the customer's browser. Machine 3 hosts [Nginx](../../../frontend/nginx.conf), which serves the bundle, falls back to the entry point on deep links and forwards API calls and WebSocket upgrades to the [gateway](../../../backend/api-gateway/src/main/resources/application.yml). The view follows the default same-origin configuration. During development [Vite](../../../frontend/vite.config.ts) provides the proxy.

- [SessionProvider](../../../frontend/src/state/session/SessionProvider.tsx) supplies a function that reads the unexpired access JWE from memory. The [HTTP client](../../../frontend/src/shared/http/httpClient.ts) uses it for the bearer header. The [refresh token](../../../frontend/src/state/session/sessionStore.ts), [one-time Google state](../../../frontend/src/modules/auth/hooks/googleAuth.ts) and [checkout keys](../../../frontend/src/modules/bookings/hooks/useQuoteHold.ts) have separate purposes in tab storage.
- [Booking updates](../../../frontend/src/modules/bookings/services/bookingUpdates.ts) authenticate at STOMP CONNECT and subscribe to `/user/queue/booking-updates`. A push or reconnect triggers an HTTP read.
- [Membership and events](../../../backend/membership-event-service/README.md) handles HTTP-09–13 for Premium, regional events, favourites and event administration. It answers PP membership queries (CP-04) on Machine 4 via `rs.cp.customer.request` and `rs.cp.customer.response`.
- PayPal sends the browser to `PAYMENT_CALLBACK_BASE_URL`, which defaults to `FRONTEND_BASE_URL`. Nginx forwards that return through the gateway. The [Payment controller](../../../backend/payment-service/src/main/java/vn/rmit/roomscanner/cp/payment/controller/PayPalCallbackController.java) redirects the browser with HTTP 303 to `/payments/:paymentId`. PayPal delivers the server webhook separately. The redirect alone cannot confirm payment.
- [PaymentPage](../../../frontend/src/pages/MembershipPages.tsx) reads HTTP-29 for a known payment ID. [Booking status](../../../frontend/src/modules/bookings/hooks/useBookingStatus.ts) checks the associated order. For Premium, [usePremiumPayment](../../../frontend/src/modules/membership/hooks/usePremiumPayment.ts) also reads HTTP-09 to check activation.
- The [profile service](../../../frontend/src/modules/profile/services/profileService.ts) gets an upload signature through Identity and sends the image directly to Cloudinary. When Google sign-in is enabled, the browser returns the code through HTTP-04. [Identity](../../../backend/identity-service/src/main/java/vn/rmit/roomscanner/cp/identity/service/GoogleIdentityClient.java) exchanges it with Google over HTTPS and verifies the ID token server-side. PayPal is the hosted option exposed by [checkout](../../../frontend/src/modules/bookings/ui/QuoteHold.tsx).
- [Search](../../../backend/search-catalogue-service/src/main/java/vn/rmit/roomscanner/cp/search/service/SearchCatalogueService.java) maps HTTP-15/16/17 to PP-01/02/03. [Rating](../../../backend/rating-service/README.md) answers CP-02 statistics and CP-03 public lists on the provider's shard, with revision-checked Redis caching. These [Kafka operations](../../../backend/cp-messaging/src/main/java/vn/rmit/roomscanner/cp/messaging/KafkaOperations.java) use Machine 4. This view omits service-to-service calls and databases outside the frontend paths.

### Shared PMS boundary

The amber inset shows planned backend responsibilities under the [signed Shared PMS contract v0.3.3](../../contracts/README.md). This revision has no live Machine 5 adapter. The SPA continues to use the gateway and never needs broker credentials.

| Owner | Planned integration | Refresh the diagram after |
| --- | --- | --- |
| Search | Merge `pms.rooms.search` results with squad results and retrieve partner details with `pms.rooms.get`. Preserve the platform in room references. | [#61](https://github.com/Sys-Arch-Des/Customer-Portal/issues/61) |
| Booking | Pin partner orders to `SHARED_PMS` for quote, release, creation, lookup, cancellation, outcomes and refund operations. | [#67](https://github.com/Sys-Arch-Des/Customer-Portal/issues/67) |
| Rating | Answer `pms.reviews.read` and show public feedback from the partner review source. | [#73](https://github.com/Sys-Arch-Des/Customer-Portal/issues/73) |

## FE-2 · Reviews business module

![Review routes through their hooks, service clients and shared transport](reviews.svg)

[Review pages](../../../frontend/src/pages/MyReviewsPage.tsx) compose the feature inside the catalogue shell. The [picker](../../../frontend/src/modules/reviews/hooks/useReviewPages.ts) follows HTTP-20 cursors through [listBookings](../../../frontend/src/modules/bookings/services/bookingService.ts). Its [eligibility check](../../../frontend/src/modules/reviews/hooks/reviewRules.ts) requires the stay identifiers, the Not Reviewed group, an approved or completed reservation, eligible status and a reached eligibility time.

[ReviewForm](../../../frontend/src/modules/reviews/ui/ReviewForm.tsx) binds the scores to [useReviewForm](../../../frontend/src/modules/reviews/hooks/useReviewForm.ts). HTTP-24 supplies options for each score group. Each category accepts up to two option IDs. Creation passes the platform in the query and the PP booking ID as `sourceBookingId`. [MyReviewsList](../../../frontend/src/modules/reviews/ui/MyReviewsList.tsx) edits in place and asks for confirmation before archiving. [reviewService](../../../frontend/src/modules/reviews/services/reviewService.ts) sends the requests.

Booking publishes eligibility on `rs.cp.booking.events`. [Rating consumes the snapshot](../../../backend/rating-service/src/main/java/vn/rmit/roomscanner/cp/rating/messaging/ReviewEligibilityListener.java) and rechecks the stay on creation. In the other direction, [Booking consumes](../../../backend/booking-service/src/main/java/vn/rmit/roomscanner/cp/booking/messaging/ReviewEventListener.java) creation and archive events on `rs.cp.rating.events` for HTTP-20 grouping. Editing the text preserves active status.

## FE-3 · RatingInput headless component

![Three caller paths into RatingInputUI and the selection callback](rating-input.svg)

[RatingInputUI](../../../frontend/src/headless/rating-input/RatingInputUI.tsx) delegates input to [useRatingInput](../../../frontend/src/headless/rating-input/useRatingInput.ts). The form owns the selected values. [ReviewCardUI](../../../frontend/src/headless/review-card/ReviewCardUI.tsx) reads the individual overall score. [ProviderRooms](../../../frontend/src/modules/search/ui/RoomViews.tsx) reads the aggregate supplied by [the catalogue hook](../../../frontend/src/modules/search/hooks/useCatalogue.ts) on HTTP-16. A missing average displays “No ratings yet”. The caller supplies the [star styling](../../../frontend/src/modules/reviews/ui/my-reviews.css).

## Reproduce and verify

Run from the repository root with Python 3.9+ and Node 22. The [renderer](render.py) uses the Python standard library. Update its baseline and the link above together when refreshing the views.

```sh
python docs/c4/frontend/render.py
git diff --exit-code -- docs/c4/frontend/*.svg
cd frontend
npm ci
npm test -- --maxWorkers=2 src/modules/search src/modules/reviews src/headless/rating-input src/headless/review-card src/modules/bookings src/modules/membership src/modules/events src/state/session src/shared/http
```

The tests exercise the implementation behind the diagrams. Review the rendered arrows and labels separately when interfaces change.
