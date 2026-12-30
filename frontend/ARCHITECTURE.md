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

The [Reviews](src/modules/reviews/README.md) and [Search](src/modules/search/README.md) modules use `ui → hook → service → shared/http`. Search exposes public routes for providers and rooms through the Gateway (HTTP-15–17). Service files do not call `fetch` directly.

The Vite development server proxies `/api/` and `/ws` to `http://localhost:8080`. The production Nginx container keeps browser calls same-origin and proxies those paths to the configurable `GATEWAY_UPSTREAM`; local Compose defaults it to `http://api-gateway:8080`, while other deployments must set the upstream reachable from the frontend container. `/` falls back to the SPA entry point.

## C4 component view

The [M2 frontend diagrams](../docs/c4/frontend/README.md) show the deployed container boundaries, the Reviews flow and how Search and Reviews share RatingInput.

```mermaid
C4Component
    title Customer Portal SPA components
    Person(customer, "Customer", "Uses the portal in a browser")
    Container_Boundary(spa, "Customer Portal SPA") {
        Component(pages, "Pages", "React", "Routes and page composition")
        Component(features, "Feature modules", "React", "UI, hooks and service operations")
        Component(headless, "Headless controls", "React hooks and components", "Form controls, RatingInput and ReviewCard")
        Component(session, "Session provider/store", "React and sessionStorage", "Stores the refresh token, keeps the access JWE in memory and schedules refresh")
        Component(http, "Shared HTTP client", "TypeScript fetch wrapper", "GET, POST, PUT, PATCH and DELETE")
    }
    System_Ext(gateway, "API Gateway", "Customer Portal backend API")
    Rel(customer, pages, "Uses", "HTTPS")
    Rel(pages, features, "Composes feature UI")
    Rel(features, headless, "Uses behavior")
    Rel(features, http, "Calls API through services")
    Rel(session, http, "Provides in-memory access JWE")
    Rel(session, features, "Refreshes through the injected Auth service")
    Rel(http, gateway, "Calls /api through the Nginx proxy", "HTTPS")
```

## Checkout and bookings (M2-42)

- The held quote opens HTTP-28 with the quote ID. Only an available PayPal option enables HTTP-19.
  If no provider is available, HTTP-31 lets the customer release the hold.
- The server callback redirects to `/payments/:paymentId`. This page reads HTTP-29 and follows the verified
  booking reference to HTTP-21. Query parameters have no effect on the result. An unresolved attempt
  blocks retry. HTTP-30 reuses a key for retries of the same failed or expired attempt.
- `/bookings` reads every HTTP-20 cursor page before showing the three group counts. `/bookings/:orderId`
  reads HTTP-21 and HTTP-29. Cancellation requires confirmation and the PP booking ID (HTTP-22).
  While the cancellation is pending, the page rechecks status every five seconds for up to
  twelve reads. HTTP-21 supplies the latest `cancellationStatus` and `refusalCode` even
  if the reservation stays approved and no push arrives. Manual refresh remains available.
  A request, a cancelled reservation and a successful return payment are separate outcomes.
- The booking list and detail screens use STOMP at `/ws`. Each connection takes the current in-memory
  access token in the CONNECT header. Pushes on `/user/queue/booking-updates` and reconnects trigger
  fresh authenticated reads. Leaving the page closes the connection. Manual refresh works during an outage.
- For integrated testing, deploy the HTTP-20 list (M2-32), HTTP-30 retries (M2-31) and HTTP-22 cancellation
  and return mirror (M2-40) alongside the Gateway, Booking, Payment and Notification services.

## Session and transport rules

- The refresh token is stored only by `state/session/sessionStore.ts` in `sessionStorage`.
- The access JWE is held in the session provider's React state/ref and supplied to the HTTP helper as an `Authorization` header. It is not exposed from session context or persisted.
- The session provider schedules silent refresh from the server's access expiry and discards any in-flight refresh when the customer signs out.
- The shared HTTP client unwraps successful `{ data: ... }` CP API envelopes before returning typed results to services.
- Tokens, credentials, and secrets are rejected as URL query parameter names. The app does not log request URLs, headers, bodies, or token values.
- Headless Button, TextField, Select, RatingInput and ReviewCard modules expose behavior/accessibility. Pages and feature UIs provide labels, markup, CSS classes, and visual states.
