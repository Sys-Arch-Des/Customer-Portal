import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

/** ISO 4217 currency with an integer amount in minor units. */
export interface Money { amount: number; currency: string }

export interface QuoteInput {
  /** Reuse the same ID to retry a request whose outcome was not confirmed (HTTP-18). */
  quoteRequestId: string;
  roomId: string;
  platformId?: string;
  checkIn: string;
  checkOut: string;
  quantity: number;
  adults: number;
  children: number;
}

export type HoldStatus = 'HELD' | 'EXPIRED' | 'RELEASE_REQUESTED' | 'RELEASED' | 'CONVERTED';

/** HTTP-18 reply: PP's authoritative price and inventory hold. */
export interface Quote {
  quoteId: string;
  quoteRequestId: string;
  roomId: string;
  providerId: string;
  checkIn: string;
  checkOut: string;
  quantity: number;
  adults: number;
  children: number;
  membership: 'STANDARD' | 'PREMIUM';
  discountPackageId: string | null;
  subtotalAmount: Money;
  discountAmount: Money;
  totalAmount: Money;
  expiresAt: string;
  holdStatus: HoldStatus;
}

/** HTTP-19 `202 Accepted` body. */
export interface OrderCheckout {
  orderId: string;
  cpPaymentId: string;
  quoteId: string;
  paymentProvider: 'PAYPAL';
  orderStatus: string;
  paymentStatus: string;
  checkoutUrl: string;
  expiresAt: string;
}

export const bookingService = {
  async requestQuote(input: QuoteInput, signal?: AbortSignal) {
    const quote = await http.post<Quote>(API.bookingQuotes, input, { signal });
    if (!quote?.quoteId || !quote.totalAmount || !quote.expiresAt) throw new Error('Invalid quote response');
    return quote;
  },
  /** The same `idempotencyKey` returns the same order and checkout; keep it for retries of one quote. */
  async createOrder(quote: Pick<Quote, 'quoteId' | 'quoteRequestId'>, idempotencyKey: string) {
    const order = await http.post<OrderCheckout>(API.bookings, {
      quoteId: quote.quoteId,
      quoteRequestId: quote.quoteRequestId,
      paymentProvider: 'PAYPAL',
    }, { idempotencyKey });
    if (!order?.orderId || !/^https:\/\//.test(order.checkoutUrl ?? '')) throw new Error('Invalid checkout response');
    return order;
  },
};

/** HTTP-20. Rejected orders have no PP reservation or review evidence. */
export interface BookingStay {
  bookingId: string | null;
  providerId: string;
  platformId: string;
  providerName: string;
  group: string;
  reservationStatus: string | null;
  reviewEligibilityStatus: string | null;
  reviewEligibleFrom: string | null;
  checkIn: string;
  checkOut: string;
}

export function listBookings(cursor: string | null) {
  const query = cursor ? '?' + new URLSearchParams({ cursor }) : '';
  return http.get<{ items: BookingStay[]; nextCursor: string | null }>(API.bookings + query);
}
