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
  login(input: LoginInput, signal: AbortSignal) {
    return http.post<LoginResult>(API.auth.login, input, { signal });
  },
  refresh(refreshToken: string, signal: AbortSignal) {
    return http.post<RefreshResult>(API.auth.refresh, { refreshToken }, { signal });
  },
  async getCurrentCustomer(accessToken: string, signal: AbortSignal) {
    const { customerId } = await http.get<{ customerId: string }>(API.currentCustomer, {
      headers: { Authorization: `Bearer ${accessToken}` },
      signal,
    });
    if (!customerId) throw new Error('The server did not return a customer ID.');
    return { id: customerId, role: 'CUSTOMER' as const };
  },
  logout(refreshToken: string) {
    return http.post<void>(API.auth.logout, { refreshToken });
  },
};
