# bookings module

Quote, checkout, booking groups, cancellation. Screens follow the M2-09 "My bookings" frames in
[Figma](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-2107).

| Route | Gateway request | Behaviour |
| --- | --- | --- |
| `/rooms/:roomId/book?<criteria>` | HTTP-17 for the room, then HTTP-18 `POST /api/v1/booking-quotes` | "Select rooms and guests". A guest sees "Sign in to book" on the same URL and continues after signing in. |
| `/booking-quotes/:quoteId` | HTTP-19 `POST /api/v1/bookings` | "Review your room hold", or "Review your member price" when PP applied a discount. It switches to "Your room hold expired" at `expiresAt`. |

- Rooms, adults and children start from the search criteria. More rooms than guests shows "Check your guest count"
  without a request.
- One `quoteRequestId` belongs to one selection. **Try again** after a `503` reuses it, so the property returns the
  same hold. Any change starts a new ID.
- `409 QUOTE_NOT_AVAILABLE` shows "This room is unavailable".
- The quote travels in router state, so a reload keeps it. Opening the URL without that state asks for a new quote.
- **Release room hold** explicitly abandons a quote before checkout through HTTP-31. Back to room preserves
  dates and guests. A release request can still be in transit to PP. Leaving the page alone does not release a hold.
- **Continue to checkout** loads payment providers. **Continue to PayPal** sends HTTP-19 with an
  idempotency key kept in session storage for that quote. A retry or reload resumes the same order.
- **My bookings** offers **Review payment** separately from the HTTP-20 groups. This tab remembers a
  payment ID per customer. The UI reads payment and order status again before showing that link. The link
  opens the status page without making a new attempt. Only a deliberate retry starts HTTP-30.
- Hold deadlines are shown in ICT.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02). Run `npm test -- src/modules/bookings`.
