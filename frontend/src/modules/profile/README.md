# profile module

Profile and avatar (CP-UI-12, M2-22, M2-68). Screens follow the "Profile & notifications" frames in
[Figma](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-6433).

| Route | Gateway request | Behaviour |
| --- | --- | --- |
| `/profile` | HTTP-07 `GET` | Read-only details, with links to the two forms and to My reviews. |
| `/profile/edit` | HTTP-07 `PATCH` | Name, phone, country, date of birth and passport number. The email cannot be changed. |
| `/profile/photo` | HTTP-07 avatar routes | Choose, crop and save a photo. |

- Registration and profile changes offer Vietnam and United States. A saved Thailand residence can be retained.
- Changing country opens a [desktop](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=446-15063) or [mobile](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=446-15105) confirmation before PATCH. **Keep editing** preserves the draft. TH to US needs confirmation but stays in the same region.
- The name is optional and registration does not ask for it. Without one, the page shows the email and its first letter.
- An empty passport field keeps the saved number, because HTTP-07 never returns it.
- The crop happens in the browser. Nothing is uploaded before **Save photo**. Cloudinary makes the final 256 × 256 photo.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).

## Exception: avatar upload to Cloudinary

`services/profileService.ts` calls our own API through `httpClient`, as the rule above says.
The one exception is `uploadToCloudinary`, which sends the image file straight to Cloudinary with `XMLHttpRequest`.

- `httpClient` only accepts relative paths to our own API (`assertSafeApiPath`). Cloudinary is an external host.
- Only `XMLHttpRequest` reports upload progress. The UI needs it for the progress bar (CP-UI-12 item 12).
- The file never passes through the Gateway. Identity signs the upload first (`POST /api/v1/customers/me/avatar/upload-signature`), then checks Cloudinary's response signature before saving the URL (`PUT /api/v1/customers/me/avatar`).
- The service refuses any upload URL that does not start with `https://api.cloudinary.com/`.