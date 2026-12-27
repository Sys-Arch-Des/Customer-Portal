# events module

Regional events and favourites for Premium customers, and event management for admins. Screens follow the "Regional
events & favourites" and "Event administration" frames in
[Figma](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-7686).

| Route | Gateway request | Behaviour |
| --- | --- | --- |
| `/events` | HTTP-11 | Ongoing and upcoming events. The filters work on the loaded list. |
| `/events/favourites` | HTTP-11, HTTP-13 | The events the customer saved. |
| `/events/:eventId` | HTTP-11, HTTP-13 | One event, to save or remove. |
| `/admin/events` | HTTP-12 | Every event with its number of favourites. Deleting asks for confirmation. |
| `/admin/events/new`, `/admin/events/:eventId/edit` | HTTP-12 | The event form. |

- The server decides who can see events. `403 PREMIUM_REQUIRED` shows the Premium offer, also when Premium ends while a
  page is open. `403` on an admin route shows "Event management is restricted".
- An admin lands on `/admin/events` after signing in. After a reload the session does not know the role (HTTP-07 has no
  role), but the admin pages still work because they rely on the server's answer.
- The form offers PP's cities. The country and the time zone come from the city.
- Not included yet: event pictures (the API has none) and the stay suggestions (M2-44).

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).
