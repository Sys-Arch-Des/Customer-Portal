# payments module

Prices shown in two currencies (PP contract D28 §4.5, M2-71). A room keeps the currency of its city and PayPal
charges USD, so a VND amount is shown with "≈ US$…" and a USD amount with "≈ … VND", as in the Figma payment and
cancellation frames.

| Gateway request | Behaviour |
| --- | --- |
| `GET /api/v1/payments/exchange-rates?currency=VND` | Public display rate (VND per 1 USD; PayPal, Vietcombank transfer or fixed), read at most once a minute. |

The display amount is an estimate and is never charged. The rate PayPal charges is locked by Payment when the
checkout opens and is returned by HTTP-29 as `fxQuote`. When the rate cannot be read, only the room currency is
shown.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).
