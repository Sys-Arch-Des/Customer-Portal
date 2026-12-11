/** Gateway base URL and API paths (FE-S02: configuration outside the layers). */
export const API_BASE_URL = import.meta.env.VITE_API_BASE_URL ?? '';

export const API = {
  auth: {
    login: '/api/v1/auth/login',
    refresh: '/api/v1/auth/refresh',
    logout: '/api/v1/auth/logout',
  },
  bookings: '/api/v1/bookings',
  reviews: { mine: '/api/v1/reviews/me', options: '/api/v1/review-options' },
} as const;

export const WS_URL = '/ws';
