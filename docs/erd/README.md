# Squad data model (as-built)

`merged-erd-cp-pp.drawio` is the shared CP + PP ERD. It starts from the Milestone 1 submission
(`Resources/Merged ERD CP and PP .drawio`) and is updated here as the schema is built (M2-26).
Open it with draw.io (desktop or app.diagrams.net). Each page is one database.

## Changes since the M1 submission

| Date | Page | Change |
|---|---|---|
| 2026-12-11 | CP · Identity · accounts and sessions | Replaced a duplicated UNIQUE note with a token-storage note: the access JWE is never stored (revocation uses `sid` in Redis); `refresh_token_hash` and `token_hash` hold hex HMAC-SHA256 of the opaque token, always 64 chars, with a CHECK on the format |
