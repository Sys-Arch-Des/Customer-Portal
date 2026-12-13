# auth module

M2-15 implements local registration, activation, login, silent refresh, and logout.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).

The desktop and mobile layouts follow the [RoomScanner register and sign-in frames](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-5501). The auth styles bundle Funnel Display, Funnel Sans and Inter with their SIL Open Font Licenses. Repeat password is checked locally and omitted from the registration request. Google sign-in is tracked separately in M2-21.

## Routes and API

| Route | API |
| --- | --- |
| `/register` | HTTP-01, register and show whether the activation email was sent |
| `/activate` | HTTP-02, submit the activation code in the JSON body |
| `/login` | HTTP-03, sign in using email or international phone |
| `/logout` | HTTP-06, request server revocation and immediately clear local session state |

Identity emails a link to `/activate?token=…`. Opening the link fills the activation code and replaces the browser URL with `/activate`. The endpoint is called when the customer confirms activation. Customers may also paste a code, and older links using `activationToken` still work.

When HTTP-02 returns `ACCOUNT_NOT_PENDING_ACTIVATION`, the activation screen clears the code, explains the account status and offers sign-in. Only expired, used or invalid links offer entry of another code.

Activation resend is tracked separately in Identity. Recovery screens show a support action only when `VITE_ACTIVATION_SUPPORT_URL` is set to a valid HTTPS help page or `mailto:` address. Leave it unset until the support destination is ready. For local development, set it in `frontend/.env.local`. For a container, pass the build argument of the same name or set it in the Compose environment. The link contains no customer details or activation token.

Leaving the login form, starting a newer sign-in or signing out cancels the pending HTTP-03 request. The login hook also checks for cancellation before applying a response that was already in flight.

Wrong credentials (`401 INVALID_CREDENTIALS`) show the fixed policy "5 failed attempts within 1 minute lock sign-in for 15 minutes." with no remaining-attempt count, so the page reveals nothing about whether the account exists (CP-LOGIN-M02). A `423 ACCOUNT_LOCKED` shows the lock screen with the server's unlock time (`lockedUntil`) and a countdown from `Retry-After`, which is relative and so unaffected by a wrong device clock. Without `Retry-After` the countdown uses `lockedUntil`. Sign-in stays disabled until the countdown ends. The lock is not kept across a page reload; the server still returns `423` until it ends.

The session provider calls HTTP-05 on reload when a refresh token is present and before the access expiry returned by the server. On reload it identifies the signed-in customer through HTTP-07 (`GET /api/v1/customers/me`). The frontend expects `accessToken` and `accessTokenExpiresAt` on refresh and replaces the refresh token only when the server supplies one. Confirm this response with Identity before live integration. The access JWE and expiry stay in memory, and only the refresh token goes in `sessionStorage`.

`RequireSession` keeps the requested route while showing restoration, retry or sign-in. My Reviews mounts only after authentication succeeds.

Registration limits passwords to 72 UTF-8 bytes and phone numbers to 1–12 digits after the international calling code. When Identity updates libphonenumber, compare `hooks/callingCodes.ts` with the sorted output of `PhoneNumberUtil.getInstance().getSupportedCallingCodes()`. After a duplicate email or phone response, editing restores the contact details, birthday and country in memory. Passwords and passport numbers must be entered again.

## Verification

`App.test.tsx` mounts the SPA with simulated API responses. It checks the first authenticated reviews request on reload, a revoked refresh token, validation before registration and editing after both contact conflicts.

Run `npm run build` and `npm test` in `frontend/`. `authService.test.ts` covers the Identity activation URL and contract requests and responses through the shared client. `authValidation.test.ts` covers the formatted phone input, `activationSupport.test.ts` checks the configured recovery destination, and `restoreSession.test.ts` covers refresh on reload, revoked tokens and interrupted requests. Live integration depends on Issue #37 and the Identity login and refresh endpoints.
