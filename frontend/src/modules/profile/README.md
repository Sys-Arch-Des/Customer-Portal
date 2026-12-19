# profile module

Profile and avatar (CP-UI-12, M2-22).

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
- Only `XMLHttpRequest` reports upload progress. The UI needs it for the "Uploading avatar… 62%" bar (CP-UI-12 item 12).
- The file never passes through the Gateway. Identity signs the upload first (`POST /api/v1/customers/me/avatar/upload-signature`), then checks Cloudinary's response signature before saving the URL (`PUT /api/v1/customers/me/avatar`).
- The service refuses any upload URL that does not start with `https://api.cloudinary.com/`.