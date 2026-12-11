# auth module

Register, activate, login, Google sign-in, logout.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).

The current implementation provides register, activation-code, login and logout flows. All operations use the shared HTTP client. The auth request/response shapes and the validation policy awaiting backend confirmation are documented in [`../../../../docs/contracts/customer-portal-auth.md`](../../../../docs/contracts/customer-portal-auth.md).
