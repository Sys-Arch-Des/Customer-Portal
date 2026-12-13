# Identity service

Registration, activation, login and sessions for the Customer Portal (port 8001, Machines 1–2).

## Endpoints

| Contract | Route | Notes |
|---|---|---|
| HTTP-01 | `POST /api/v1/auth/register` | |
| HTTP-02 | `POST /api/v1/auth/activate` | |
| HTTP-03 | `POST /api/v1/auth/login` | email or E.164 phone |
| HTTP-05 | `POST /api/v1/auth/refresh` | rotates the refresh token |
| HTTP-06 | `POST /api/v1/auth/logout` | 204; body refresh token, optional `Authorization` |
| HTTP-07 | `GET /api/v1/customers/me` | requires `Authorization: Bearer <access JWE>` |

## Access token (shared with the Gateway, M2-18)

- JWE compact serialization, `alg` = `dir`, `enc` = `A256GCM`, header `typ` = `JWT`.
- Key: `JWE_KEY_BASE64`, base64 of exactly 32 random bytes. Identity and Gateway must use the same value.
  Generate with `openssl rand -base64 32`. Never commit it.
- Claims: `sub` (user ID), `role` (`CUSTOMER` or `ADMIN`), `sid` (session ID), `iat`, `exp`. Lifetime 15 minutes.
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

- 5 failures within 60 seconds lock for 15 minutes. Recovery: wait for the lock to end. A correct password
  during the lock still returns 423, and does not extend the lock. A successful login resets the counters.
- Two counters, either can lock: per account on the shard (`login_failure`, `user_account.locked_until`;
  email and phone share it) and per normalized identifier in Routing Redis
  (`identity:login-fail:id:<id>`, `identity:login-lock:id:<id>`), also for identifiers with no account.
- 401 `INVALID_CREDENTIALS` and 423 `ACCOUNT_LOCKED` (`lockedUntil` and `Retry-After`) are identical whether
  or not the identifier exists. 403 `ACCOUNT_NOT_ACTIVATED` is returned only after a correct password.

## Login routing (CP-LOGIN-U03, U04)

- Email: Routing Redis `identity:route:email:<email>` → shard ID; on a miss, `account_directory`, then cached.
- Phone: `account_directory.phone_e164`.
- Only the resolved shard is queried. An identifier with no route gets 401 after zero shard queries.