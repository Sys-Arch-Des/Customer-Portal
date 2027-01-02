# membership module

Premium purchase and status. Screens follow the "Premium membership · M2-10 · M2-35" frames in
[Figma](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-7097).

| Route | Gateway request | Behaviour |
| --- | --- | --- |
| `/membership` | HTTP-09 | The Premium offer, or the active membership. |
| `/membership/buy` | HTTP-10 | Opens the PayPal checkout. |
| `/payments/:paymentId` | HTTP-29, HTTP-09 | Checks the payment every 3 seconds for a minute, until it ends or Premium is active. A booking payment opens the M2-42 page. |

The header shows a Premium badge while the membership is active. The price shows a "≈ … VND" estimate from the
`payments` module display rate; PayPal still charges USD 100.00. Not included yet: the "Renew Premium" screen (HTTP-09
has no past end date).

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).
