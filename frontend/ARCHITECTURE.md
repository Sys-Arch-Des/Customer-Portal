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

The Reviews and Auth modules use `ui → hook → service → shared/http`. Service files do not call `fetch` directly. Auth payloads and the validation assumptions awaiting identity-service alignment are recorded in [`docs/contracts/customer-portal-auth.md`](../docs/contracts/customer-portal-auth.md).

The Vite development server and production Nginx container keep browser API calls same-origin: `/api/` and `/ws` are forwarded to the `api-gateway` Compose service, while `/` falls back to the SPA entry point.

## C4 component view

```mermaid
C4Component
    title Customer Portal SPA components
    Person(customer, "Customer", "Uses the portal in a browser")
    Container_Boundary(spa, "Customer Portal SPA") {
        Component(pages, "Pages", "React", "Routes and page composition")
        Component(features, "Feature modules", "React", "UI, hooks and service operations")
        Component(auth, "Auth module", "React and TypeScript", "Register, activate, sign in and sign out through auth services")
        Component(headless, "Headless controls", "React hooks", "Reusable behavior and accessibility")
        Component(session, "Session provider/store", "React and sessionStorage", "Keeps access JWE in memory and refresh token in sessionStorage")
        Component(http, "Shared HTTP client", "TypeScript fetch wrapper", "GET, POST, PUT, PATCH and DELETE")
    }
    System_Ext(gateway, "API Gateway", "Customer Portal backend API")
    Rel(customer, pages, "Uses", "HTTPS")
    Rel(pages, features, "Composes feature UI")
    Rel(features, auth, "Composes auth pages")
    Rel(features, headless, "Uses behavior")
    Rel(features, http, "Calls API through services")
    Rel(session, http, "Provides in-memory access JWE")
    Rel(http, gateway, "Calls /api through the Nginx proxy", "HTTPS")
```

## Session and transport rules

- The refresh token is stored only by `state/session/sessionStore.ts` in `sessionStorage`.
- The access JWE is held in the session provider's React state/ref and supplied to the HTTP helper as an `Authorization` header. It is not exposed from session context or persisted.
- The session provider restores sessions with the refresh endpoint and rotates the refresh token one minute before the 15-minute access JWE lifetime ends.
- Tokens, credentials, and secrets are rejected as URL query parameter names. The app does not log request URLs, headers, bodies, or token values.
- Headless Button, TextField, Select, and RatingInput modules expose behavior/accessibility. Pages and feature UIs provide labels, markup, CSS classes, and visual states.
