# Frontend architecture

The frontend keeps pages, business features, behavior primitives, transport, and session state in separate layers:

```text
src/
  pages/                 routes and page-level presentation
  modules/<feature>/     business feature code
    ui/                  feature components and styles
    hooks/               feature state and orchestration
    services/            typed API operations through shared/http
  headless/<component>/  reusable behavior with no feature or visual styling
  shared/                HTTP transport, API paths and global styles
  state/session/         in-memory user/access token and refresh-token storage
```

The Reviews module demonstrates `ui → hook → service → shared/http`. Service files do not call `fetch` directly. Other feature folders follow the same layout as their screens are implemented.

The Vite development server and production Nginx container keep browser API calls same-origin: `/api/` and `/ws` are forwarded to the `api-gateway` Compose service, while `/` falls back to the SPA entry point.

## Session and transport rules

- The refresh token is stored only by `state/session/sessionStore.ts` in `sessionStorage`.
- The access JWE is held in the session provider's React state/ref and supplied to the HTTP helper as an `Authorization` header. It is not exposed from session context or persisted.
- Tokens, credentials, and secrets are rejected as URL query parameter names. The app does not log request URLs, headers, bodies, or token values.
- Headless Button, TextField, Select, and RatingInput modules expose behavior/accessibility. Pages and feature UIs provide labels, markup, CSS classes, and visual states.
