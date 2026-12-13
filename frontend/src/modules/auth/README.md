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

Identity emails a link to `/activate?token=…`. Opening the link fills the activation code and replaces the browser URL with `/activate`. The endpoint is called when the customer confirms activation. Customers may also paste a code, and older links using `activationToken` still work. If the registration response reports that email delivery failed, the page directs the customer to support. Identity does not yet provide a resend endpoint.

The session provider calls HTTP-05 on reload when a refresh token is present and before the access expiry returned by the server. On reload it identifies the signed-in customer through HTTP-07 (`GET /api/v1/customers/me`). The frontend expects `accessToken` and `accessTokenExpiresAt` on refresh and replaces the refresh token only when the server supplies one. Confirm this response with Identity before live integration. The access JWE and expiry stay in memory, and only the refresh token goes in `sessionStorage`.

## Verification

Run `npm run build` and `npm test` in `frontend/`. `authService.test.ts` covers contract requests and responses through the shared client, `authValidation.test.ts` covers input checks, and the refresh and logout tests cover session expiry and cancellation. Final validation parity and live integration depend on Issue #37 and the Identity login and refresh endpoints.
