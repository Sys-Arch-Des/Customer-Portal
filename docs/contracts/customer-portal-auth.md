# Customer Portal auth API contract (frontend proposal)

This contract supports M2-15 and is intended to align with Identity work M2-13 (#37) and M2-14 (#38). Those backend tasks are still open, so the request fields and validation policy below are a frontend proposal that must be checked against the backend before integration is marked complete.

All endpoints are relative to the API gateway and use JSON. Credentials, activation codes, access JWEs and refresh tokens are sent in request bodies or authorization headers; they must not appear in URLs or logs. Errors use the shared envelope `{ "error": { "code", "message", "retryable", "fieldErrors": [{ "field", "message" }] } }`.

| Operation | Endpoint | Request body | Successful response |
| --- | --- | --- | --- |
| Register | `POST /api/v1/auth/register` | `{ displayName, email, phone, password, countryCode }` | `{ message? }`; activation code is sent to email |
| Activate | `POST /api/v1/auth/activate` | `{ email, code }` | `{ activated: true, message? }` |
| Login | `POST /api/v1/auth/login` | `{ identifier, password }`; identifier is email or E.164 phone | `AuthSession` |
| Refresh | `POST /api/v1/auth/refresh` | `{ refreshToken }` | `AuthSession` with rotated refresh token |
| Logout | `POST /api/v1/auth/logout` | `{ refreshToken }` | `204 No Content` |

`AuthSession` is `{ user: { id, role, displayName? }, accessToken, refreshToken }`. The access JWE lifetime is 15 minutes; the SPA refreshes at 14 minutes and refreshes once on page startup when a refresh token exists. The access JWE is opaque to the SPA and stays in memory. The refresh token is stored in `sessionStorage` and replaced after each successful refresh.

The current client validation proposal requires a non-empty name (up to 100 characters), a valid email (up to 254 characters), a valid E.164 phone number, a two-letter ISO 3166-1 country code, and an 8–128 character password containing uppercase, lowercase and numeric characters. The backend must remain authoritative and return field errors for invalid direct requests. Identity owners should confirm or adjust these rules and the DTO names before integration.
