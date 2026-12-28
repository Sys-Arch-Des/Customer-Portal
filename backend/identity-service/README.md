# Identity service

Registration, activation, login and sessions for the Customer Portal (port 8001, Machines 1–2).

## Endpoints

| Contract | Route | Notes |
|---|---|---|
| HTTP-01 | `POST /api/v1/auth/register` | |
| HTTP-02 | `POST /api/v1/auth/activate` | |
| HTTP-03 | `POST /api/v1/auth/login` | email or E.164 phone |
| HTTP-04 | `POST /api/v1/auth/google/exchange` | 200 with the HTTP-03 body for a Google account; 202 with a `registrationToken` for a new one |
| HTTP-04 | `POST /api/v1/auth/google/register` | 201 with the HTTP-03 body; creates the Google account |
| HTTP-05 | `POST /api/v1/auth/refresh` | rotates the refresh token |
| HTTP-06 | `POST /api/v1/auth/logout` | 204; body refresh token, optional `Authorization` |
| HTTP-07 | `GET /api/v1/customers/me` | requires `Authorization: Bearer <access JWE>` |
| HTTP-07 | `PATCH /api/v1/customers/me` | requires `Authorization: Bearer <access JWE>`; body `phone`, `countryOfResidence`, `birthday`, optional `displayName` and `passportNumber`. Leaving one out keeps the saved value, `""` removes it |
| HTTP-08 | `POST /api/v1/customers/me/avatar/upload-signature` | requires `Authorization`; returns signed Cloudinary upload parameters |
| HTTP-08 | `PUT /api/v1/customers/me/avatar` | requires `Authorization`; body `publicId`, `version`, `format`, `signature` from Cloudinary's response |
| §8.16 | `GET /internal/v1/customers/{customerId}/contact` | service to service only, no Gateway route; returns `{"email": "..."}` for Notification; 404 `CUSTOMER_NOT_FOUND` |

## Country of residence

`GET /api/v1/auth/countries` lists Vietnam (VN, +84, shard 1) and the United States (US, +1, shard 2).
HTTP-01 and HTTP-04 use the same directory lookup as a new residence in HTTP-07.
A phone's international calling code is independent of residence.

Deploy Identity V4 before the new frontend and refresh older clients. V4 changes only the directory's country mapping.
Keep the existing shard 2 DSN, database and volume names, including the historical `identity-shard-th` hostname.
The directory still routes existing accounts by shard ID. Legacy TH residents can sign in and edit their other fields
without changing country. Once they choose VN or US, they cannot switch back to TH.
TH to US stays on shard 2. Moves between shard 1 and shard 2 use the existing account migration.

## Access token (shared with the Gateway, M2-18)

- JWE compact serialization, `alg` = `dir`, `enc` = `A256GCM`, header `typ` = `JWT`.
- Key: `JWE_KEY_BASE64`, base64 of exactly 32 random bytes. Identity and Gateway must use the same value.
  Generate with `openssl rand -base64 32`. Never commit it.
- Claims: `sub` (user ID), `role` (`CUSTOMER` or `ADMIN`), `sid` (session ID), `iat`, `exp`. Lifetime 15 minutes.
          A Google SSO account also gets `idp` (`GOOGLE`) and `google_sub` (Google's account ID), also after a refresh.
- Validation order: decrypt, check `exp`, then check revocation. Any failure is 401.
  If the revocation Redis cannot be reached, return 503 and never let the request through.
- Reference implementation: `service/AccessTokens.java` and `service/AccessTokenGuard.java`.

## Revocation (CP-LOGIN-M03, M04)

- Dedicated revocation Redis (`REVOCATION_REDIS_HOST`/`PORT`), separate from routing and rate-limit Redis.
- Key `revoked:sid:<sid>`, value `1`, TTL = the full access token lifetime (15 minutes). This covers every
  access token of the session, including one issued by a refresh just before logout.
- Written on logout and when a reused refresh token is detected. A token is revoked if the key exists.

## Refresh token

- Opaque `<shardId>.<sessionId>.<secret>`, lifetime 7 days, rotated on every refresh.
- Only its SHA-256 is stored, in `auth_session` on the account shard. A rotated-out token presented again
  revokes the whole session.

## Login lockout (CP-LOGIN-M02)

- 5 failures within 60 seconds lock for 15 minutes. Recovery: wait for the lock to end. Attempts during the
  lock do not extend it. A successful login resets the counters.
- The identifier that reached its own fifth failure answers 423, even with the correct password.
- An identifier answers 423 only on its own fifth failure. Before that it answers 401 `INVALID_CREDENTIALS`,
  also when its failure is the one that completes the account count (for example 3 email + 2 phone failures),
  and also while the account is already locked. During the account lock the password is not checked, and
  each attempt still counts toward the identifier's own lock. Sign-in stays refused on both identifiers until
  the account lock ends.
- Two counters, either can lock: per account on the shard (`login_failure`, `user_account.locked_until`;
  email and phone share it) and per normalized identifier in Routing Redis
  (`identity:login-fail:id:<id>`, `identity:login-lock:id:<id>`), also for identifiers with no account.
- 401 `INVALID_CREDENTIALS` and 423 `ACCOUNT_LOCKED` (`lockedUntil` and `Retry-After`) are identical whether
  or not the identifier exists. 403 `ACCOUNT_NOT_ACTIVATED` is returned only after a correct password.

## Login routing (CP-LOGIN-U03, U04)

- Email: Routing Redis `identity:route:email:<email>` → shard ID; on a miss, `account_directory`, then cached.
- Phone: `account_directory.phone_e164`.
- Only the resolved shard is queried. An identifier with no route gets 401 after zero shard queries.

## Customer events (M2-35)

- `customer.activated` (`customerId`, `activatedAt`) on `rs.cp.identity.events`, keyed by the customer ID.
- A job announces active customers without `user_account.activation_announced_at` every 5 seconds
  (`cp.identity.announcement-interval`). It covers password and Google accounts and customers from before the event.
- Accounts are on the shards and the outbox is in the directory database, so they cannot share one transaction. The
  event is stored first and the account is marked afterwards. An event can repeat but is never lost.

## Google sign-in (HTTP-04, M2-21)

- Authorization code flow. The SPA sends Google's `code` and the redirect URI; Identity exchanges the code with
  `GOOGLE_CLIENT_SECRET`, verifies the ID token (RS256 with Google's keys, issuer, audience = `GOOGLE_CLIENT_ID`,
  expiry) and accepts only a verified Google email. The redirect URI must equal
  `<FRONTEND_BASE_URL>/auth/google/callback`.
- Existing Google account (route found by `account_directory.sso_subject`): a new session, the HTTP-03 body.
- New Google identity: 202 with a 10-minute encrypted `registrationToken`. `POST /google/register` then takes the
  token plus phone, country of residence, birthday and an optional passport, and creates an `ACTIVE` account with
  `auth_provider = GOOGLE` and no password on the shard of the country (CP-REG-U01..U03). No activation email.
- The Google email already belongs to another account: 409 `EMAIL_ALREADY_IN_USE`, never a merge.
- A Google account has no `password_hash`, so password login always fails with 401 `INVALID_CREDENTIALS`.
- Configuration: `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` (never commit them). Without them HTTP-04 returns 503.
  In Google Cloud the OAuth client is a *Web application* with `<FRONTEND_BASE_URL>/auth/google/callback` as an
  authorized redirect URI.
- Tests: `GoogleSignInFlowTests` replaces Google with a fake `GoogleIdentityVerifier`.