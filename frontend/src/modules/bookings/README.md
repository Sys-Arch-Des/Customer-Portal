# bookings module

Quote, checkout, booking groups, cancellation. Screens follow the M2-09 "My bookings" frames in
[Figma](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-2107).

| Route | Gateway request | Behaviour |
| --- | --- | --- |
| `/rooms/:roomId/book?<criteria>` | HTTP-17 for the room, then HTTP-18 `POST /api/v1/booking-quotes` | "Select rooms and guests". A guest sees "Sign in to book" on the same URL and continues after signing in. |
| `/booking-quotes/:quoteId` | HTTP-19 `POST /api/v1/bookings` | "Review your room hold", or "Review your member price" when PP applied a discount. It switches to "Your room hold expired" at `expiresAt`. |
| `/payments/:paymentId` | `GET /api/v1/payments/{paymentId}` | Read the verified booking payment and fetch the associated order after the provider redirect. |
| `/bookings` | `GET /api/v1/bookings` | Load all pages and group stays into Pending and Active, Not Reviewed and Past. |
| `/bookings/:orderId` | `GET /api/v1/bookings/{orderId}` | Show order, reservation, payment and refund states. STOMP events trigger a fresh read. |

- Rooms, adults and children start from the search criteria. More rooms than guests shows "Check your guest count"
  without a request.
- One `quoteRequestId` belongs to one selection. **Try again** after a `503` reuses it, so the property returns the
  same hold. Any change starts a new ID.
- `409 QUOTE_NOT_AVAILABLE` shows "This room is unavailable".
- The quote travels in router state, so a reload keeps it. Opening the URL without that state asks for a new quote.
- **Continue to checkout** loads the available payment providers. **Continue to PayPal** sends HTTP-19 with
  an `Idempotency-Key` kept in `sessionStorage` for that quote. A retry
  or reload resumes the same order. On `202` the browser opens PayPal's `checkoutUrl`.
- Hold deadlines are shown in ICT, the time zone of Squad 7's Vietnamese and Thai properties.

An eligible reservation uses `POST /api/v1/bookings/{bookingId}/cancellation` with an idempotency key.
For Joint rooms, the link retains `platformId` across sign-in, detail lookup and HTTP-18.
The partner quote form accepts only Squad 1 PP and Team 9 PP. An unknown or repeated platform
cannot fall back to a Team 13 room. Booking rule refusals stay on the selection page.
See [shared PMS bookings](../../../../backend/booking-service/README.md#shared-pms-bookings-m2-43).

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02). Run `npm test -- src/modules/bookings`.
