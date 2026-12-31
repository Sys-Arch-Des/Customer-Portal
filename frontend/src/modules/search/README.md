# search module

Public routes for guests and signed-in customers, based on the [M2-09 frames](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=226-14).

| Route | Gateway request | Behaviour |
| --- | --- | --- |
| `/search` | HTTP-15 `GET /api/v1/providers` | Submit a city, two-letter country, dates, guest counts and optional filters. |
| `/providers/:providerId/rooms` | HTTP-16 `GET /api/v1/providers/{providerId}/rooms` | Carry the submitted criteria into the room list. |
| `/rooms/:roomId` | HTTP-17 `GET /api/v1/rooms/{roomId}` | Send dates for a local room. Partner rooms also need the platform ID and party size. |

Use a partner city identifier such as `hcmc` with `VN`. Only submitted criteria appear in navigation links. The keyword is trimmed and lowercased. Each selected room type and amenity is a repeated query parameter. PP matches listings across the entire catalogue. The UI never filters a single page to simulate a complete search.

The next cursor stays in memory. Scrolling near **Load more stays** requests another page. The same button works without IntersectionObserver. A failed request preserves the previous results and allows a retry. A new search cancels pending requests.

Provider cards show the minimum nightly rate. Room listings show the nightly rate and the estimated stay total, calculated from ISO currency minor units × nights × rooms. The detail page highlights the total. Both room views suppress the estimate when the requested room count exceeds stock or the guests exceed total capacity. No quote or inventory hold is created.

When a direct room link has full search criteria, HTTP-16 supplies the provider name missing from HTTP-17. Navigation from the room list reuses its name. A dates-only link or failed lookup still shows the provider ID and branch address from HTTP-17. The Machine 3 UI-only deployment needs a reachable Gateway, Search Catalogue and responding PP service for live results.

Run `npm test -- src/modules/search` in `frontend` for validation and routed integration tests with mocked HTTP responses.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).

## Shared PMS search (M2-37)

HTTP-15 keeps Team 13 provider summaries in `data.items` and its opaque cursor in `data.nextCursor`.
The same response includes `partnerRooms`, `partnerNextCursor` and `partnersUnavailable`.
Each cursor advances only its own source. Send both `cursor` and `partnerCursor` while both are present.
If one ends, omit it on subsequent pages. The limit applies separately to each source.
A partner outage or a partial inventory response displays a warning and preserves PP results.

Use `/rooms/{roomId}?platformId=...&checkIn=...&checkOut=...&adults=...&children=...&rooms=...`
on HTTP-17 for a partner listing. The platform and room IDs together identify a room. Leaving out
`platformId` preserves PP-03. Partner details include the provider, address, room size, property times,
amenities, estimated price and booking rules when supplied. Joint rooms link to [partner checkout](../bookings/README.md) with their platform ID.

The [Search service setup](../../../../backend/search-catalogue-service/README.md) describes the private
fixture broker and its independent client file.
