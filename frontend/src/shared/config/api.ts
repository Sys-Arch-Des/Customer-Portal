// Gateway base URL and API paths (FE-S02: configuration outside the layers).
export const API_BASE_URL = import.meta.env.VITE_API_BASE_URL ?? '';

export const API = {
  auth: {
    register: '/api/v1/auth/register',
    activate: '/api/v1/auth/activate',
    login: '/api/v1/auth/login',
    refresh: '/api/v1/auth/refresh',
    logout: '/api/v1/auth/logout',
    googleExchange: '/api/v1/auth/google/exchange',
    googleRegister: '/api/v1/auth/google/register',
  },
  currentCustomer: '/api/v1/customers/me',
  profile: {
    me: '/api/v1/customers/me',
    avatarSignature: '/api/v1/customers/me/avatar/upload-signature',
    avatar: '/api/v1/customers/me/avatar',
  },
  catalogue: {
    providers: '/api/v1/providers',
    rooms: (id: string) => `/api/v1/providers/${encodeURIComponent(id)}/rooms`,
    room: (id: string) => `/api/v1/rooms/${encodeURIComponent(id)}`,
  },
  membership: {
    mine: '/api/v1/memberships/me',
    purchases: '/api/v1/memberships/purchases',
  },
  events: '/api/v1/events',
  event: (eventId: string) => '/api/v1/events/' + encodeURIComponent(eventId),
  eventFavourite: (eventId: string) => '/api/v1/events/' + encodeURIComponent(eventId) + '/favourite',
  adminEvents: '/api/v1/admin/events',
  adminEvent: (eventId: string) => '/api/v1/admin/events/' + encodeURIComponent(eventId),
  adminEventCities: '/api/v1/admin/events/cities',
  bookings: '/api/v1/bookings',
  booking: (orderId: string) => '/api/v1/bookings/' + encodeURIComponent(orderId),
  notifications: '/api/v1/notifications',
  notificationRead: (id: string) => '/api/v1/notifications/' + encodeURIComponent(id) + '/read',
  paymentProviders: '/api/v1/payments/providers',
  exchangeRates: '/api/v1/payments/exchange-rates',
  payment: (id: string) => '/api/v1/payments/' + encodeURIComponent(id),
  bookingQuotes: '/api/v1/booking-quotes',
  bookingQuoteRelease: (quoteId: string) => `/api/v1/booking-quotes/${encodeURIComponent(quoteId)}/release`,
  reviews: {
    mine: '/api/v1/reviews/me',
    options: '/api/v1/review-options',
    byId: (reviewId: string) => `/api/v1/reviews/${encodeURIComponent(reviewId)}`,
    forProvider: (providerId: string) => `/api/v1/providers/${encodeURIComponent(providerId)}/reviews`,
  },
} as const;

export const WS_URL = '/ws';
