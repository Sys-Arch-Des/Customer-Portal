# auth module

M2-15 implements local registration, activation, login, silent refresh, and logout.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).

The desktop and mobile layouts follow the [RoomScanner register and sign-in frames](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-5501). The auth styles bundle Funnel Display, Funnel Sans and Inter with their SIL Open Font Licenses. Repeat password is checked locally and omitted from the registration request. Google sign-in (M2-21) is described below..

## Routes and API

| Route | API |
| --- | --- |
| `/register` | HTTP-01, register and show whether the activation email was sent |
| `/activate` | HTTP-02, submit the activation code in the JSON body |
| `/login` | HTTP-03, sign in using email or international phone |
| `/logout` | HTTP-06, request server revocation and immediately clear local session state |
| `/auth/google/callback` | HTTP-04, exchange Google's code, then sign in or complete the missing details |

Identity emails a link to `/activate?token=…`. Opening the link fills the activation code and replaces the browser URL with `/activate`. The endpoint is called when the customer confirms activation. Customers may also paste a code, and older links using `activationToken` still work.

When HTTP-02 returns `ACCOUNT_NOT_PENDING_ACTIVATION`, the activation screen clears the code, explains the account status and offers sign-in. Only expired, used or invalid links offer entry of another code.

Activation resend is tracked separately in Identity. Recovery screens show a support action only when `VITE_ACTIVATION_SUPPORT_URL` is set to a valid HTTPS help page or `mailto:` address. Leave it unset until the support destination is ready. For local development, set it in `frontend/.env.local`. For a container, pass the build argument of the same name or set it in the Compose environment. The link contains no customer details or activation token.

Leaving the login form, starting a newer sign-in or signing out cancels the pending HTTP-03 request. The login hook also checks for cancellation before applying a response that was already in flight.

Wrong credentials (`401 INVALID_CREDENTIALS`) show the fixed policy "5 failed attempts within 1 minute lock sign-in for 15 minutes." The page omits remaining attempts to avoid disclosing whether the account exists (CP-LOGIN-M02).

For `423 ACCOUNT_LOCKED`, the countdown uses `Retry-After` (seconds or HTTP date) and falls back to `lockedUntil`. The “Try again at” label uses `lockedUntil` when available. The response `Date` header provides the clock for converting between absolute times and delays. If it is missing or invalid, that conversion uses the device clock. Sign-in stays disabled until the countdown ends. With no timing information the page shows the lock message without a timer. After a reload the server still enforces the lock.

The session provider calls HTTP-05 on reload when a refresh token is present and before the access expiry returned by the server. On reload it identifies the signed-in customer through HTTP-07 (`GET /api/v1/customers/me`). The frontend expects `accessToken` and `accessTokenExpiresAt` on refresh and replaces the refresh token only when the server supplies one. Confirm this response with Identity before live integration. The access JWE and expiry stay in memory, and only the refresh token goes in `sessionStorage`.

`RequireSession` keeps the requested route while showing restoration, retry or sign-in. My Reviews mounts only after authentication succeeds.

Registration limits passwords to 72 UTF-8 bytes and phone numbers to 1–12 digits after the international calling code. When Identity updates libphonenumber, compare `hooks/callingCodes.ts` with the sorted output of `PhoneNumberUtil.getInstance().getSupportedCallingCodes()`. After a duplicate email or phone response, editing restores the contact details, birthday and country in memory. Passwords and passport numbers must be entered again.

## Google sign-in (M2-21)

"Continue with Google" appears on `/register` and `/login` only when `VITE_GOOGLE_CLIENT_ID` is set (the same public value as `GOOGLE_CLIENT_ID`; Compose passes it to the build). It sends the browser to Google with a one-time `state` kept in `sessionStorage`. Google returns to `/auth/google/callback`, which checks the `state`, removes the code from the URL and sends it to HTTP-04 once.

An existing Google account is signed in directly. A new Google identity sees "Complete your details" (CP-UI-02): the Google email is read-only and the form asks for phone, country of residence, birthday and an optional passport number, with no password fields. "Save and continue" creates the account and signs in. Cancelling on Google's consent screen shows "Google sign-in was cancelled" and creates nothing.

## Verification

`App.test.tsx` mounts the SPA with simulated API responses. It checks the first authenticated reviews request on reload, a revoked refresh token, validation before registration and editing after both contact conflicts.

Run `npm run build` and `npm test` in `frontend/`. `authService.test.ts` covers the Identity activation URL and contract requests and responses through the shared client. `authValidation.test.ts` covers the formatted phone input, `activationSupport.test.ts` checks the configured recovery destination, and `restoreSession.test.ts` covers refresh on reload, revoked tokens and interrupted requests. Live integration depends on Issue #37 and the Identity login and refresh endpoints.
