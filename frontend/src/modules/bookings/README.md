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
- **Continue to checkout** sends HTTP-19 with an `Idempotency-Key` kept in `sessionStorage` for that quote. A retry
  or reload resumes the same order. On `202` the browser opens PayPal's `checkoutUrl`.
- Hold deadlines are shown in ICT, the time zone of Squad 7's Vietnamese and Thai properties.

The payment choice, PayPal return page and booking groups are M2-42. PayPal is the only provider, so checkout
starts directly from the quote for now.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02). Run `npm test -- src/modules/bookings`.
