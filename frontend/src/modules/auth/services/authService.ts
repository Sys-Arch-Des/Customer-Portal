import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

export interface AuthUser {
  id: string;
  role: 'CUSTOMER' | 'ADMIN';
  displayName?: string;
}

export interface AuthSession {
  user: AuthUser;
  accessToken: string;
  refreshToken: string;
}

export interface RegisterRequest {
  displayName: string;
  email: string;
  phone: string;
  password: string;
  countryCode: string;
}

export interface ActivateRequest {
  email: string;
  code: string;
}

export interface LoginRequest {
  identifier: string;
  password: string;
}

let refreshInFlight: { token: string; promise: Promise<AuthSession> } | null = null;

/** Auth calls carry credentials in JSON bodies and never put them in URLs or logs. */
export const authService = {
  register: (payload: RegisterRequest) =>
    http.post<{ message?: string }>(API.auth.register, payload, { skipAuthorization: true }),

  activate: (payload: ActivateRequest) =>
    http.post<{ activated: boolean; message?: string }>(API.auth.activate, payload, { skipAuthorization: true }),

  login: (payload: LoginRequest) =>
    http.post<AuthSession>(API.auth.login, payload, { skipAuthorization: true }),

  refresh: (refreshToken: string): Promise<AuthSession> => {
    if (refreshInFlight?.token === refreshToken) return refreshInFlight.promise;
    const promise = http.post<AuthSession>(API.auth.refresh, { refreshToken }, { skipAuthorization: true })
      .finally(() => {
        if (refreshInFlight?.promise === promise) refreshInFlight = null;
      });
    refreshInFlight = { token: refreshToken, promise };
    return promise;
  },

  logout: (refreshToken: string) =>
    http.post<void>(API.auth.logout, { refreshToken }, { skipAuthorization: true }),
};
