import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

export interface RegisterInput {
  email: string;
  phone: string;
  countryOfResidence: string;
  birthday: string;
  password: string;
  passportNumber?: string;
}

interface RegisterResult {
  customerId: string;
  email: string;
  accountStatus: 'PENDING_ACTIVATION';
  activationEmailSent: boolean;
}

export interface LoginInput {
  identifier: string;
  password: string;
}

export interface LoginResult {
  customer: { customerId: string; email: string; role: 'CUSTOMER' | 'ADMIN' };
  accessToken: string;
  accessTokenExpiresAt: string;
  refreshToken: string;
  refreshTokenExpiresAt: string;
  tokenType: 'Bearer';
}

interface ActivationResult {
  customerId: string;
  accountStatus: 'ACTIVE';
  activatedAt: string;
}

export interface RefreshResult {
  accessToken: string;
  accessTokenExpiresAt: string;
  refreshToken?: string;
}

export const authService = {
  register(input: RegisterInput) {
    return http.post<RegisterResult>(API.auth.register, input);
  },
  activate(activationToken: string) {
    return http.post<ActivationResult>(API.auth.activate, { activationToken });
  },
  login(input: LoginInput) {
    return http.post<LoginResult>(API.auth.login, input);
  },
  refresh(refreshToken: string, signal: AbortSignal) {
    return http.post<RefreshResult>(API.auth.refresh, { refreshToken }, { signal });
  },
  logout(refreshToken: string) {
    return http.post<void>(API.auth.logout, { refreshToken });
  },
};
